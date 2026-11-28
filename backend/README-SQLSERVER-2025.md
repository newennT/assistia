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
