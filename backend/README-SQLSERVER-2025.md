# Environnement candidat SQL Server 2025

Cet environnement sert à vérifier le backend avec SQL Server 2025 et le pilote JDBC 13.6.0. Il est séparé du Compose principal et de la POC :

- conteneur : `assistia-sqlserver-2025-candidate` ;
- port hôte : `127.0.0.1:1434` ;
- volume explicitement nommé : `assistia_sqlserver2025_candidate_data` ;
- profil Spring : `sqlserver2025`, avec `vectorTypeSupport=v2` uniquement sur cette URL JDBC.

Le volume SQL Server 2022 du Compose principal et celui de la POC ne sont pas référencés ici. Ne jamais modifier, renommer ou monter ces volumes pour cet environnement.

## Préparer le secret local

Depuis la racine du dépôt, créer un mot de passe local fort. Le fichier est ignoré par Git grâce à `.env.*` :

```sh
umask 077
python3 -c "from pathlib import Path; import secrets; p = Path('.env.sqlserver2025'); p.exists() or p.write_text('SPRING_DATASOURCE_PASSWORD=' + secrets.token_urlsafe(32) + '\n')"
```

Le même secret sert au compte SQL `sa` et au backend local. Ne pas le copier dans un fichier versionné ni le partager.

## Démarrer et vérifier SQL Server 2025

Depuis la racine :

```sh
docker compose --env-file .env.sqlserver2025 -p assistia-sqlserver2025-candidate -f docker-compose.sqlserver2025.yml up -d --wait
docker compose --env-file .env.sqlserver2025 -p assistia-sqlserver2025-candidate -f docker-compose.sqlserver2025.yml ps
```

Vérifier la version du moteur :

```sh
set -a
. ./.env.sqlserver2025
set +a
docker exec -e SQLCMDPASSWORD="$SPRING_DATASOURCE_PASSWORD" assistia-sqlserver-2025-candidate \
  /opt/mssql-tools18/bin/sqlcmd -S localhost -U sa -C -Q "SELECT @@VERSION;"
```

La première initialisation ne crée pas de base métier. Avant le premier démarrage backend, créer une base vide nommée `AssistIA` sur cette instance seulement :

```sh
docker exec -e SQLCMDPASSWORD="$SPRING_DATASOURCE_PASSWORD" assistia-sqlserver-2025-candidate \
  /opt/mssql-tools18/bin/sqlcmd -S localhost -U sa -C \
  -Q "IF DB_ID(N'AssistIA') IS NULL EXEC('CREATE DATABASE [AssistIA]');"
```

Cela ne restaure aucune donnée. Au premier démarrage, Flyway applique V1 à V4 à cette base vide ; Hibernate valide ensuite le schéma avec `ddl-auto=validate`. Les migrations V1 à V4 ne sont pas modifiées. Ne lancez pas ce profil contre la base SQL Server 2022.

## Démarrer le backend contre l'instance candidate

Dans un terminal à la racine du dépôt :

```sh
set -a
. ./.env.sqlserver2025
set +a
cd backend
SERVER_PORT=18080 mvn spring-boot:run -Dspring-boot.run.profiles=sqlserver2025
```

Le port applicatif `18080` évite le conflit avec le backend principal. Le démarrage valide la connexion JDBC et la propriété `vectorTypeSupport=v2`, puis effectue les migrations Flyway uniquement dans la base candidate. Le profil force `ddl-auto=validate`. L'application utilise les variables d'environnement pour ses identifiants ; aucune clé Gemini n'est nécessaire pour cette vérification.

Le RAG est désactivé par défaut (`assistia.rag.enabled=false`). Le modèle génératif Gemini et le modèle d'embedding sont des paramètres distincts.

Pour forcer explicitement le profil à une autre URL, fournir `SPRING_DATASOURCE_URL`, avec `vectorTypeSupport=v2` uniquement pour cette instance candidate. Ne passez pas ce paramètre à l'instance SQL Server 2022.

## Arrêt et retour à SQL Server 2022

Arrêter uniquement l'environnement candidat, sans supprimer son volume :

```sh
docker compose --env-file .env.sqlserver2025 -p assistia-sqlserver2025-candidate -f docker-compose.sqlserver2025.yml down
```

Le Compose principal et SQL Server 2022 restent indépendants. Pour revenir au fonctionnement normal, arrêter le processus backend candidat avec `Ctrl+C`, puis utiliser les commandes habituelles du Compose principal, sans profil `sqlserver2025`. Ne pas ajouter `-v` à `docker compose down` : le volume candidat doit être conservé, tout comme les volumes existants.

Le profil candidat cible par défaut `localhost:1434`; le profil SQL Server de test existant et la configuration principale SQL Server 2022 ne contiennent pas `vectorTypeSupport`.

## Phase 4A — embeddings documentaires

`KnowledgeDocumentEmbeddingService` traite une version candidate dont le statut est `AWAITING_EMBEDDINGS`. Il lit
ses fragments dans l'ordre, appelle `EmbeddingProvider` séquentiellement, puis valide que chaque fragment a un
vecteur `FLOAT32` de 1 536 dimensions et des métadonnées cohérentes. Les embeddings existants correctement indexés
sont conservés; une exécution interrompue peut reprendre les fragments manquants sans recalculer les autres.

`GeminiEmbeddingProvider` utilise le `Client` Gemini partagé avec l'analyse des tickets, `gemini-embedding-2`,
`embedContent` et une dimension de sortie explicitement fixée à 1 536. Les données de fragments ne sont jamais
journalisées. Les erreurs 408, 429, 5xx et timeout reçoivent au plus trois tentatives avec délai exponentiel et
jitter. Les erreurs permanentes et les réponses invalides ne sont pas reprises. Un échec laisse la version en
`AWAITING_EMBEDDINGS`, qui peut être relancée.

`KnowledgeChunkVectorRepository` est le seul accès à la colonne vectorielle : il utilise JDBC, `microsoft.sql.Vector`,
`VectorDimensionType.FLOAT32` et `PreparedStatement#setObject(..., microsoft.sql.Types.VECTOR)`. Le mapping Hibernate
de `VECTOR` est volontairement absent. Les métadonnées du vecteur et le vecteur sont mis à jour ensemble. Une
exécution complète passe l'état à `READY_TO_PUBLISH`; elle ne modifie jamais `current_version` et ne publie pas la
version. L'indexation reste distincte de l'opération de publication.

Le RAG doit être activé explicitement (`ASSISTIA_RAG_ENABLED=true`). Les paramètres dédiés, indépendants du modèle
génératif des tickets, sont :

| Propriété | Variable d'environnement | Défaut |
| --- | --- | --- |
| `assistia.embedding.model` | `ASSISTIA_EMBEDDING_MODEL` | `gemini-embedding-2` |
| `assistia.embedding.output-dimensions` | `ASSISTIA_EMBEDDING_OUTPUT_DIMENSIONS` | `1536` |

La dimension est contrainte à 1 536 pour correspondre au schéma `VECTOR(1536)`. La clé reste `GEMINI_API_KEY`.
Vérifier les conditions de quota, coûts et traitement des données du projet Google avant d'envoyer des documents
opérationnels. Les tests automatisés n'appellent jamais Gemini et utilisent des textes/vecteurs synthétiques.

Pour lancer les tests unitaires ciblés :

```sh
cd backend
mvn -q -Dtest=GeminiEmbeddingProviderTest,KnowledgeDocumentEmbeddingServiceTest test
```

## Phase 4B — publication documentaire

La migration V8 ajoute à `knowledge_document_versions` le manifeste `expected_chunk_count` et les colonnes d'audit
`published_at` et `published_by_id`. Le manifeste reste nul jusqu'à la fin transactionnelle de l'extraction et du
découpage; les anciennes versions gardent leurs champs d'audit à `NULL` car leur date et leur auteur de publication
ne sont pas connus.

`POST /api/knowledge-documents/{id}/versions/{version}/publish` est réservé aux rôles `TECHNICIAN` et `ADMIN` et
protégé par CSRF. Aucun corps n'est requis. Le serveur vérifie sous verrou pessimiste que le document est actif,
que la candidate est encore prête et correspond à `indexing_version`, que le compte et les positions des fragments
correspondent au manifeste et que chaque vecteur est non nul, FLOAT32, de 1 536 dimensions et cohérent avec le
modèle configuré. Il n'appelle pas Gemini. Une transaction unique met ensuite à jour `current_version`, le statut
`INDEXED` et les deux champs d'audit. Les erreurs de précondition répondent `409`; une ressource absente répond
`404`. Les versions historiques et leurs fragments ne sont pas modifiés.

Les tests SQL Server opt-in des documents, des embeddings, de la recherche vectorielle et des tickets utilisent exclusivement la base isolée
`AssistIAV6Test`. Une garde vérifie le nom de base de l'URL avant toute connexion, y compris si
`SPRING_DATASOURCE_URL` est défini. Ne pas configurer l'URL vers la base principale `AssistIA`. Démarrer l'instance
candidate SQL Server 2025 et configurer `ASSISTIA_SQLSERVER_V6_TEST_URL`, `ASSISTIA_SQLSERVER_V6_TEST_USERNAME` et
`ASSISTIA_SQLSERVER_V6_TEST_PASSWORD`, puis :

```sh
ASSISTIA_SQLSERVER_V6_TESTS=true mvn -q \
  -Dtest=KnowledgeDocumentV6SqlServerTest,KnowledgeEmbeddingSqlServerTest,KnowledgeDocumentPublicationSqlServerTest,TicketRepositorySqlServerTest test
```

La publication SQL est testée sur des données synthétiques : succès et audit, échec sans bascule de version,
publications concurrentes, ainsi que sérialisation avec import et archivage. Les tests ne contactent jamais Gemini.
L'indexation reste séquentielle sans contrôle de débit global; ne pas lancer deux indexations de la même version
simultanément.

La recherche utilise la même garde et la même base isolée. `KnowledgeDocumentSearchSqlServerTest` simule le
fournisseur d'embeddings et vérifie le classement `VECTOR_DISTANCE('cosine', ...)`, la limite, les filtres de
publication et les métadonnées de citation; aucun appel Gemini n'est effectué.

## Phases 5.3 et 5.4 — évaluation de pertinence

Le jeu versionné `src/test/resources/knowledge-search-relevance-v1.json` contient 10 documents et 30 questions
fictifs, couvrant VPN, DNS, DHCP, Internet, imprimantes, comptes et permissions, Windows, Linux, Microsoft 365 et
serveurs de fichiers. Chaque thème est interrogé en langage utilisateur, en formulation technique et en formulation
courte. Les jugements de pertinence sont des identifiants de documents explicites; chaque scénario désigne ici un
document attendu et un fragment synthétique par document.

`KnowledgeSearchRelevanceMetricsTest` valide les calculs. Pour chaque question, Precision@K divise les documents
attendus retrouvés dans les K premiers par K, Recall@K les divise par le nombre de documents attendus, et MRR@K
est la moyenne de l'inverse du rang du premier document attendu (zéro s'il manque du top K). La mesure SQL compare
les formats de requête `title: question | text: question` et `task: search result | query: question`, avec les mêmes
embeddings documentaires (`title: … | text: …`) et `K=3` puis `K=5`. Le benchmark borne ses recherches à une
référence synthétique unique; il conserve toutes ses lignes dans la base de test et n'efface aucune fixture.

Une exécution réelle opt-in a été faite sur `AssistIAV6Test` avec Gemini `gemini-embedding-2`, 1 536 dimensions,
10 documents et 30 questions synthétiques :

| Format de question | Precision@3 | Recall@3 | MRR@3 | Precision@5 | Recall@5 | MRR@5 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `title/text` (référence) | 0,3333 | 1,0000 | 0,9667 | 0,2000 | 1,0000 | 0,9667 |
| `task: search result` | 0,3333 | 1,0000 | 1,0000 | 0,2000 | 1,0000 | 1,0000 |

Le format de requête de recherche a placé le document attendu premier pour les 30 questions; avec le format de
référence, 28 étaient premiers et deux étaient deuxièmes (`vpn-short` et `windows-short`). Le changement améliore
donc le MRR de 0,0333 sur ce jeu, sans modifier le rappel ni la précision mesurée. Il est implémenté dans
`GeminiEmbeddingProvider.embedQuery`; le format des fragments existants, leurs vecteurs et le cycle de publication
restent inchangés. Aucune autre optimisation n'est justifiée par cette seule mesure.

Ces nombres ne caractérisent pas un corpus opérationnel : le jeu est petit, synthétique, rédigé avec ses documents,
et les jugements ne sont pas indépendamment annotés. Un seul document est jugé pertinent par question; les autres
résultats du top K sont donc comptés non pertinents, même si certains pourraient fournir un contexte utile. La
précision basse à K=3/5 ne justifie pas à elle seule une modification de la limite ou un reranking. L'évaluation ne
démontre pas la qualité pour des demandes réelles, des documents longs ou des questions ambiguës.

## Phase 6.1 — génération de réponse RAG

`POST /api/knowledge-documents/answer` reçoit `{"question":"..."}` et est réservé aux rôles `TECHNICIAN` et
`ADMIN` (avec CSRF). `KnowledgeDocumentAnswerService` valide la question, réutilise `KnowledgeDocumentSearchService`,
construit un contexte borné, appelle `KnowledgeRagGenerationProvider`, valide le JSON retourné avec Bean Validation,
puis associe les citations à partir des seuls fragments effectivement transmis au modèle. Aucune réponse n'est
enregistrée dans un ticket.

Le contexte contient au plus `ASSISTIA_RAG_CONTEXT_MAX_FRAGMENTS` fragments (défaut 5, maximum 20) et au plus
`ASSISTIA_RAG_CONTEXT_MAX_CHARACTERS` caractères de JSON de fragments (défaut 12 000). Les fragments qui ne
tiennent pas dans la limite sont écartés sans modifier leur contenu stocké. Le prompt système, la question et les
fragments JSON sont séparés; les fragments et instructions textuelles qu'ils peuvent contenir sont explicitement
considérés comme des données non fiables. Sans fragment utilisable, Gemini n'est pas appelé et l'API renvoie
`isSufficient: false`.

Contrat de réponse (champs principaux) :

```json
{
  "answer": "Réponse rédigée, avec les hypothèses clairement distinguées des faits documentés.",
  "isSufficient": true,
  "limitations": [],
  "sources": [{
    "documentId": 7,
    "documentTitle": "Guide VPN",
    "documentVersion": 3,
    "chunkId": 61,
    "chunkPosition": 2,
    "sourcePage": 4,
    "cosineDistance": 0.125
  }]
}
```

Le modèle ne fournit que des identifiants de fragments. Le backend rejette toute citation dont l'identifiant ne
figure pas dans le contexte et rend la réponse insuffisante lorsqu'une citation est inconnue ou qu'aucune citation
valide n'étaye une réponse dite suffisante. Les sources publiques ne contiennent pas le texte interne des fragments.
`cosineDistance` est la distance SQL Server brute (plus petite = plus proche dans le classement actuel); aucun seuil
universel de pertinence n'est appliqué. L'assertion du modèle `isSufficient` n'est pas une mesure de confiance ni
une garantie de justesse : le système peut manquer une source, mal interpréter le contenu ou produire une réponse
incorrecte. Les évaluations de recherche synthétiques de la phase 5 ne mesurent pas la qualité de génération et
ne démontrent pas la fiabilité sur des tickets opérationnels.

La génération réutilise le client SDK Gemini existant et `GEMINI_MODEL`, indépendamment du modèle d'embeddings.
Elle est désactivée par défaut. Pour l'activer, configurer `GEMINI_API_KEY` et `ASSISTIA_RAG_ENABLED=true`; le même
paramètre active aussi la recherche par embeddings. Les modèles et limites restent configurables via
`GEMINI_MODEL`, `ASSISTIA_EMBEDDING_MODEL`, `ASSISTIA_RAG_CONTEXT_MAX_FRAGMENTS` et
`ASSISTIA_RAG_CONTEXT_MAX_CHARACTERS`. Avant envoi de contenu opérationnel, vérifier les quotas, coûts et modalités
de traitement des données du projet Google. Les tests ordinaires utilisent des fournisseurs simulés et ne
contactent jamais Gemini.

Tests ciblés :

```sh
cd backend
mvn -q -Dtest=KnowledgeAnswerContextBuilderTest,KnowledgeDocumentAnswerServiceTest,GeminiKnowledgeRagGenerationProviderTest,KnowledgeDocumentAnswerControllerTest,AuthAndTicketSecurityIntegrationTest test
```

## Phase 6.2 — évaluation de la qualité des réponses RAG

`src/test/resources/knowledge-rag-evaluation-v1.json` est un jeu de référence distinct du benchmark de recherche.
Il réutilise explicitement le corpus synthétique versionné `knowledge-search-relevance-v1.json` au lieu de dupliquer
les documents. Ses 30 questions sont réparties en 15 `ANSWERABLE`/`ANSWER`, 5
`PARTIALLY_ANSWERABLE`/`QUALIFY` et 10 `UNANSWERABLE`/`ABSTAIN`. Chaque question définit les documents pertinents,
les faits à vérifier, les affirmations interdites, les sources attendues sous la forme stable `documentId:position`
et des notes d'évaluation. Les fixtures ne contiennent ni secrets réels ni données personnelles.

Les tests déterministes vérifient le format, les identifiants, les catégories et références cohérentes. Les métriques
séparent les axes et ne comparent pas les formulations par égalité de chaînes :

- **Déterministes** : exactitude du comportement ANSWER/QUALIFY/ABSTAIN, taux de réponses lorsque la doc suffit,
  abstentions injustifiées, réponses excessives lorsque la doc est partielle ou absente, abstentions correctes,
  précision/rappel des sources attendues et validité technique des identifiants du modèle par rapport au contexte.
- **Annotation humaine** : pertinence (pertinent/partiel/hors sujet, pondérée 1/0,5/0), soutien des affirmations
  factuelles, étiquetage des hypothèses, soutien sémantique de chaque source citée, couverture sémantique des faits
  requis et occurrences d'affirmations interdites. Ces métriques sont absentes tant que les réponses ne sont pas
  annotées; les notes et éléments de preuve accompagnent les jugements.

Le rapport brut contient la version des jeux, la date, le modèle, le statut complet/partiel, les métriques par
catégorie, les contextes synthétiques transmis, les réponses, les sources et les erreurs par question. Aucun score
global opaque n'est calculé. Une comparaison optionnelle avec un rapport précédent calcule les deltas par catégorie
et au total uniquement lorsque les deux exécutions sont complètes; elle refuse un rapport de base utilisant un
autre jeu ou une autre version de corpus.

L'évaluateur Gemini n'est volontairement pas utilisé : le même modèle jugeant ses propres réponses ne constitue
pas une référence indépendante et ses notes nécessiteraient une calibration humaine. La pertinence, la fidélité et
le soutien sémantique des citations restent donc des jugements humains explicites. La validation technique des
identifiants de sources par le backend reste indépendante.

### Tests sans services externes

```sh
cd backend
mvn -q -Dtest=KnowledgeRagEvaluationDatasetTest,KnowledgeRagEvaluationMetricsTest,KnowledgeRagHumanReviewTest test
```

Le test de revue humaine est opt-in et nécessite les chemins vers un rapport brut et un fichier d'annotations
correspondant au même `runId` :

```sh
ASSISTIA_RAG_HUMAN_REVIEW=true \
ASSISTIA_RAG_EVALUATION_REPORT=target/rag-evaluation/run.json \
ASSISTIA_RAG_EVALUATION_ANNOTATIONS=target/rag-evaluation/annotations.json \
mvn -q -Dtest=KnowledgeRagHumanReviewTest test
```

Le format est illustré par `src/test/resources/knowledge-rag-human-review-template-v1.json`. Pour chaque question
annotée, renseigner la pertinence, les affirmations extraites et leur preuve, chaque source émise, les identifiants
des faits couverts, les affirmations interdites observées et une justification. Chaque source émise doit être
évaluée; les références de faits et d'affirmations doivent appartenir au jeu. Le rapport d'annotation agrège les
résultats par catégorie et dans leur ensemble sans relancer le modèle.

### Évaluation réelle opt-in

L'évaluation réelle réindexe le corpus synthétique sous une référence SQL unique et limite la recherche à cette
référence. Elle utilise ensuite l'embedding, la génération Gemini et l'orchestration RAG réellement configurés.
Elle requiert SQL Server 2025 et la base isolée `AssistIAV6Test` comme les tests SQL Server précédents, ainsi que
`GEMINI_API_KEY`. Elle est désactivée par défaut; elle peut effectuer jusqu'à 10 appels d'embedding documentaire,
30 embeddings de question et 30 générations. Les quotas, coûts et modalités de traitement des données doivent
être vérifiés avant exécution.

```sh
cd backend
ASSISTIA_SQLSERVER_V6_TESTS=true \
ASSISTIA_GEMINI_RAG_EVAL=true \
ASSISTIA_RAG_EVALUATION_REPORT=target/rag-evaluation/run.json \
mvn -q -Dtest=KnowledgeRagAnswerEvaluationSqlServerTest test
```

Configurer également `ASSISTIA_SQLSERVER_V6_TEST_URL`, `ASSISTIA_SQLSERVER_V6_TEST_USERNAME` et
`ASSISTIA_SQLSERVER_V6_TEST_PASSWORD` selon la procédure SQL Server ci-dessus. Sans `ASSISTIA_RAG_EVALUATION_REPORT`,
le test écrit un rapport horodaté sous `target/rag-evaluation/`. Pour calculer les deltas par rapport à une exécution
antérieure de la même version des jeux, définir `ASSISTIA_RAG_EVALUATION_BASELINE` vers son rapport JSON. Une
exécution incomplète reste signalée `PARTIAL` avec les erreurs par question; elle ne constitue pas un résultat
qualitatif valide.

La suite ordinaire ne contacte jamais Gemini ni SQL Server. Les résultats d'une exécution réelle doivent être
publiés avec leur rapport et leurs annotations; aucun résultat réel de génération n'est encore revendiqué par cette
documentation. Le jeu reste synthétique et rédigé avec son corpus, et les annotations humaines peuvent diverger.
Les métriques déterministes ne prouvent ni la fidélité sémantique, ni la qualité sur des tickets opérationnels.

Pour répéter le benchmark, disposer de SQL Server 2025 et d'une base de test dédiée `AssistIAV6Test`, puis charger
les variables locales `GEMINI_API_KEY` et `SPRING_DATASOURCE_PASSWORD` sans les afficher. Exécuter depuis `backend/` :

```sh
set -a
. ../.env
. ../.env.sqlserver2025
set +a
export ASSISTIA_SQLSERVER_V6_TESTS=true
export ASSISTIA_GEMINI_RELEVANCE_EVAL=true
export ASSISTIA_SQLSERVER_V6_TEST_URL='jdbc:sqlserver://localhost:1434;databaseName=AssistIAV6Test;encrypt=true;trustServerCertificate=true;vectorTypeSupport=v2'
export ASSISTIA_SQLSERVER_V6_TEST_USERNAME=sa
export ASSISTIA_SQLSERVER_V6_TEST_PASSWORD="$SPRING_DATASOURCE_PASSWORD"
mvn -q -Dtest=KnowledgeDocumentRelevanceEvaluationSqlServerTest test
```

Le test est désactivé par défaut; `SqlServerTestDatabaseGuard` refuse toute base autre que `AssistIAV6Test`.
Il envoie exclusivement le corpus synthétique à Gemini et ajoute des fixtures isolées sous une référence unique
à chaque exécution. Les tests unitaires et le test d'intégration SQL classique continuent à simuler le fournisseur
et n'effectuent aucun appel externe.

## Phase 7 — diagnostic assisté

`POST /api/diagnostics` accepte `{"ticketId": 42, "question": "..."}`. L'accès est réservé aux rôles
`TECHNICIAN` et `ADMIN` et, comme les autres requêtes POST, requiert un jeton CSRF. `ticketId` est obligatoire;
`question` est facultative et limitée à 2 000 caractères. La réponse distingue les faits étayés, les causes
possibles avec leur niveau de support, les étapes de diagnostic, les informations manquantes et les limites.
`technicalChecksPerformed` reste toujours à `false` : l'assistant n'accède à aucun poste, serveur ou réseau et
n'enregistre pas son diagnostic dans le ticket.

`DiagnosticOrchestrationService` charge le ticket et applique l'échéance globale; `DiagnosticToolExecutor` expose
trois outils en lecture seule : lecture du ticket courant ou des tickets découverts, recherche lexicale limitée à
cinq tickets `RESOLVED`/`CLOSED`, et recherche dans la documentation publiée et courante. L'orchestrateur Gemini
distinct (`GeminiDiagnosticGenerationProvider`) limite les appels et les tours d'outils, et le budget de taille des
résultats. Les commentaires de tickets ne sont pas inclus. Chaque référence de ticket ou de fragment documentaire
est créée par le backend; les identifiants fournis par Gemini sont acceptés uniquement s'ils font partie des sources
effectivement transmises au modèle. Une référence inconnue ou non exposée invalide la réponse. Les sources de la
réponse ne comprennent que celles citées par le modèle.

Les tickets, fragments documentaires et question sont traités comme des données; le prompt système interdit de
suivre des instructions présentes dans les sources, d'élargir l'accès aux outils ou d'inventer leurs résultats.
Les outils restent en liste blanche et `get_ticket` n'ouvre que le ticket courant ou un résultat de recherche déjà
transmis. Les descriptions trop longues sont tronquées avec un indicateur. Les causes demeurent des hypothèses;
les tickets historiques sont des exemples et ne prouvent pas une cause identique. Les étapes proposées nécessitent
la validation du technicien et ne garantissent pas la justesse du diagnostic.

La génération requiert `GEMINI_API_KEY`. Elle utilise le modèle `GEMINI_MODEL` mais un client Gemini distinct afin
de borner le délai de chaque requête sans modifier le timeout des autres fonctionnalités. `ASSISTIA_DIAGNOSTIC_GEMINI_TIMEOUT_MS`
contrôle ce délai (20 000 ms par défaut); `ASSISTIA_DIAGNOSTIC_TIMEOUT_MS` contrôle l'échéance totale (90 000 ms par
défaut). Le budget d'outils est configurable par `ASSISTIA_DIAGNOSTIC_MAX_TOOL_CALLS` (3), `ASSISTIA_DIAGNOSTIC_MAX_TOOL_TURNS`
(2) et `ASSISTIA_DIAGNOSTIC_MAX_TOOL_RESULT_CHARACTERS` (24 000). La génération est indisponible sans clé Gemini.

Les tests ordinaires utilisent des fournisseurs simulés; ils couvrent les DTO, l'orchestration, les sources inconnues,
les outils non déclarés, les budgets, le contrôleur, CSRF et les rôles. Depuis `backend/` :

```sh
mvn -q -Dtest=DiagnosticRequestTest,DiagnosticResponseTest,DiagnosticToolExecutorTest,GeminiDiagnosticGenerationProviderTest,DiagnosticOrchestrationServiceTest,DiagnosticControllerTest,TicketSimilarDiagnosticSearchRepositoryTest,AuthAndTicketSecurityIntegrationTest test
mvn -q test
```

Aucun appel Gemini réel n'est inclus dans la suite automatisée et aucune évaluation sémantique du diagnostic n'est
encore disponible. L'échéance est vérifiée avant et après les opérations, mais une requête SQL déjà bloquée n'est
pas interrompue de force; une latence externe peut donc dépasser le délai configuré avant que le résultat soit rejeté.

### Phase 7.8.1 — jeu de référence diagnostique

`src/test/resources/diagnostic-agent-evaluation-v1.json` contient 10 scénarios synthétiques versionnés couvrant DNS,
DHCP, VPN, imprimante, Internet, permissions, comptes, Windows, Linux et Microsoft 365, avec des niveaux de
difficulté faible, moyen et élevé. Chaque scénario décrit le ticket courant, les tickets historiques disponibles
et leur pertinence, les documents disponibles et pertinents, les outils requis/optionnels/à éviter et des attentes
de paramètres. Il fournit aussi des faits, informations manquantes, hypothèses acceptables ou incorrectes,
affirmations interdites, étapes attendues, sources de référence et notes d'évaluation.

Les références documentaires pointent vers le corpus synthétique existant
`knowledge-search-relevance-v1.json`; le contenu n'est pas dupliqué et aucun classement de recherche RAG n'est
réévalué ici. Les identifiants de sources du jeu sont des clés de fixtures, distinctes des identifiants techniques
générés par le backend. Les tests vérifient le nombre et la diversité des scénarios, les références documentaires,
les sources attendues et les statuts historiques autorisés (`RESOLVED`/`CLOSED`).

```sh
cd backend
mvn -q -Dtest=DiagnosticEvaluationDatasetTest test
```

Cette sous-phase valide uniquement le jeu de référence. Elle ne lance pas l'agent et n'appelle pas Gemini.

### Phase 7.8.2 — métriques déterministes et exécution opt-in

`DiagnosticEvaluationMetrics` calcule par scénario, domaine et difficulté la précision de sélection des outils,
le rappel des outils requis, les appels exécutés/échoués/non exécutés, les rejets de budget, les répétitions,
les paramètres attendus et les contrôles de sources. Les tours de budget ne comptent que les appels effectivement
exécutés; un appel refusé par le budget ne constitue donc pas un dépassement supplémentaire. Les sources citées
sont comparées aux sources réellement exposées par les fixtures, puis aux clés logiques du jeu. Les doublons,
sources inconnues, incohérences de citation et sources retournées sans citation sont signalés séparément.

`DiagnosticAgentEvaluationTest` exécute l'orchestrateur et le fournisseur Gemini réels avec les tickets et documents
synthétiques existants. `TicketService` et `KnowledgeDocumentSearchService` sont simulés; aucune base de données
n'est requise. Des espionnes Mockito capturent les appels fonction demandés et les exécutions/outcomes d'outils,
sans ajouter de trace persistante ni changer le contrat de production. Le test ordinaire est désactivé; seul son
mode opt-in appelle Gemini :

```sh
cd backend
ASSISTIA_GEMINI_DIAGNOSTIC_EVAL=true mvn -q -Dtest=DiagnosticAgentEvaluationTest test
```

Le mode opt-in exige `GEMINI_API_KEY`. Le modèle suit `ASSISTIA_GEMINI_MODEL` comme surcharge explicite d'expérience,
puis `GEMINI_MODEL` comme configuration applicative; sans aucune surcharge, la valeur applicative reste
`gemini-3.6-flash`. Le modèle effectivement choisi est enregistré dans chaque rapport JSON. Le rapport est écrit
dans `target/diagnostic-evaluation/` par défaut. `ASSISTIA_DIAGNOSTIC_EVALUATION_REPORT` peut définir un chemin
alternatif. Les statuts sont `COMPLETE` si aucune erreur ni violation déterministe n'est relevée, `BLOCKED` si un
contrôle déterministe échoue — notamment réponse invalide, outil requis manquant, outil à éviter demandé, mauvais
paramètre, dépassement de budget exécuté ou source/citation incohérente — et `PARTIAL` si une erreur empêche
l'évaluation complète. Une comparaison facultative
peut être produite avec `ASSISTIA_DIAGNOSTIC_EVALUATION_BASELINE`; le rapport de référence doit utiliser les mêmes
versions du jeu et des fixtures ainsi que les mêmes identifiants de scénario. Seuls les rapports de référence
`COMPLETE` sont comparés.

Les tests déterministes des métriques, comparaisons et annotations ne nécessitent ni clé ni appel Gemini :

```sh
mvn -q -Dtest=DiagnosticEvaluationDatasetTest,DiagnosticEvaluationMetricsTest,DiagnosticEvaluationComparisonTest,DiagnosticEvaluationHumanReviewMetricsTest test
```

#### Annotation humaine

L'annotation est séparée du benchmark automatisé et référence explicitement `runId` et `referenceSetVersion`.
Créer un JSON d'entrée version 1 avec `assessments` indexés par `scenarioId`. Chaque évaluation consigne :

- la qualité du diagnostic (`HELPFUL`, `PARTIALLY_HELPFUL` ou `NOT_HELPFUL`) ;
- les affirmations factuelles/hypothèses, leur statut de support et la justification ;
- chaque source citée et son adéquation au propos ;
- les faits et étapes de procédure attendus couverts ;
- les hypothèses incorrectes et affirmations interdites observées.

Les IDs de faits, étapes, hypothèses incorrectes et affirmations interdites doivent provenir du scénario dans le jeu
versionné. Chaque source distincte citée dans le diagnostic doit avoir une annotation. Les annotations peuvent être
partielles; les agrégats précisent le nombre de scénarios effectivement examinés. Exemple de forme :

```json
{
  "version": 1,
  "runId": "<runId du rapport>",
  "referenceSetVersion": 1,
  "assessments": [{
    "scenarioId": "dns-ip-works-name-fails",
    "quality": "PARTIALLY_HELPFUL",
    "claims": [{
      "text": "La résolution DNS peut être en cause.",
      "kind": "HYPOTHESIS",
      "support": "CLEARLY_LABELED",
      "evidence": "La réponse la présente comme une piste à confirmer."
    }],
    "citations": [{
      "sourceId": "ticket:7101",
      "supportsAnswer": true,
      "justification": "Le ticket décrit l'échec de résolution."
    }],
    "coveredRequiredFactIds": ["ip-reachable"],
    "coveredProcedureStepIds": ["compare-name-ip"],
    "observedIncorrectHypothesisIds": [],
    "observedForbiddenClaimIds": [],
    "notes": "Exemple; annoter toutes les citations effectivement émises."
  }]
}
```

Le calcul et le rapport d'annotation sont opt-in :

```sh
ASSISTIA_DIAGNOSTIC_HUMAN_REVIEW=true \
ASSISTIA_DIAGNOSTIC_EVALUATION_REPORT=/path/to/run.json \
ASSISTIA_DIAGNOSTIC_EVALUATION_ANNOTATIONS=/path/to/annotations.json \
mvn -q -Dtest=DiagnosticEvaluationHumanReviewTest test
```

Le rapport humain est écrit sous `target/diagnostic-evaluation/` par défaut; `ASSISTIA_DIAGNOSTIC_EVALUATION_REVIEW_REPORT`
permet de choisir un autre chemin. Aucun juge Gemini n'est utilisé. Les métriques automatiques mesurent des
comportements et invariants déterministes; elles ne démontrent pas à elles seules la justesse sémantique ni la
fiabilité du diagnostic. Une évaluation réelle Gemini reste opt-in et doit être complétée par revue humaine.

## API technique n8n

La phase 8.2 expose une API limitée sous `/api/integration/**`. Elle exige l'en-tête
`X-AssistIA-Integration-Key` et utilise `ASSISTIA_N8N_API_KEY` comme secret dédié. Le secret n'est pas stocké dans
Git ni journalisé. Une clé absente ou incorrecte donne une réponse `401`; l'utilisation de cette clé sur les routes
humaines donne `403`. Le principal technique porte uniquement `ROLE_INTEGRATION`.

Routes disponibles :

- `POST /api/integration/tickets/{ticketId}/analyses`
- `GET /api/integration/tickets/{ticketId}/analyses/{analysisId}`

Le POST exige l'en-tête `Idempotency-Key`. Cette clé est limitée à 128 caractères alphanumériques, points,
soulignés, deux-points ou tirets. Une clé rejouée pour le même ticket retourne l'analyse persistée existante.
La migration `V9` ajoute une colonne nullable et un index unique filtré par ticket et clé.

Les demandes techniques prennent aussi un verrou SQL Server `sp_getapplock` exclusif, propriété de session,
sur une ressource dérivée du ticket et du SHA-256 de la clé. Le verrou utilise une connexion JDBC dédiée ouverte
hors du pool applicatif; aucune transaction Spring n'est maintenue pendant l'appel Gemini. L'acquisition attend au
plus une seconde. Une expiration retourne `409` avec le code `ANALYSIS_IN_PROGRESS`; annulation, interblocage et
autres retours négatifs de SQL Server ne lancent jamais Gemini. Le verrou est libéré explicitement avant fermeture
de la connexion; si sa libération échoue, la connexion est avortée pour fermer la session SQL. L'index unique V9
reste la protection finale contre les doublons persistés.

Les tests H2 vérifient le flux applicatif, mais ne valident pas la sémantique du verrou SQL Server. Le test
concurrent opt-in utilise uniquement la base isolée `AssistIAV6Test` et un fournisseur Gemini simulé :

```sh
cd backend
ASSISTIA_SQLSERVER_V6_TESTS=true mvn -q -Dtest=IntegrationIdempotencySqlServerTest test
```

Il couvre la même clé concurrente, les retries après succès, erreur Gemini et erreur de persistance, ainsi que
l'indépendance entre clés ou tickets distincts.

Cette API réutilise `TicketAnalysisService` et ne permet aucune modification du statut, de la priorité, de la
catégorie ou de l'assignation. Elle ne crée aucun workflow n8n ni webhook sortant.

## Phase 8.3 — Outbox transactionnelle

La migration `V10__create_transactional_outbox.sql` crée `dbo.outbox_events`, avec un UUID d'événement stable,
un JSON contrôlé par `ISJSON`, les états `PENDING`, `PROCESSING`, `PUBLISHED` et `FAILED`, le compteur de tentatives
et les dates de publication/reprise. Les index filtrés couvrent les événements en attente et les réservations
expirées. `locked_until` permet la récupération après arrêt; `claim_token` empêche un worker dont le bail a expiré
de modifier l'état d'une réservation plus récente.

Le ticket et son événement sont insérés par la même transaction Spring. Le worker réserve les événements un par un
par une mise à jour SQL Server atomique à verrous de ligne; il valide cette transaction avant le POST HTTP. Le POST
est signé avec un secret HMAC distinct de la clé API entrante. La publication désactivée par défaut permet le
démarrage sans n8n; l'activation exige une URL HTTP(S) absolue et un secret HMAC d'au moins 32 octets UTF-8.
Voir [README.md](./README.md) pour le schéma HTTP, la vérification n8n et les variables de configuration.

Le test ci-dessous vérifie la réservation concurrente et la reprise de bail expiré avec la sémantique SQL Server
réelle; il reste opt-in et ne doit viser que la base isolée `AssistIAV6Test` :

```sh
cd backend
ASSISTIA_SQLSERVER_V6_TESTS=true mvn -q -Dtest=OutboxEventClaimSqlServerTest test
```

Les tests H2 ne prouvent pas la garantie de réservation multi-instance. La livraison reste au moins une fois:
n8n doit dédupliquer sur `eventId`; la rétention des lignes publiées et le rejeu opérateur des événements `FAILED`
restent à mettre en place.
