# AssistIA — API tickets et authentification

## Configurer l'analyse Gemini avec Docker Compose

Docker Compose lit les variables `${GEMINI_API_KEY}` depuis l'environnement du shell ou le fichier `.env` à la
racine du dépôt. Les fichiers `.env.example` et `backend/.env` ne sont pas chargés automatiquement. Créer le fichier
attendu à partir de l'exemple, renseigner la clé, puis recréer le backend :

```sh
cp .env.example .env
```

Après avoir remplacé la valeur de `GEMINI_API_KEY` dans `.env` :

```sh
docker compose up -d --force-recreate backend
```

Le backend reçoit la clé au démarrage via `docker-compose.yml`. Pour une exécution sans Docker, définir
`GEMINI_API_KEY` dans l'environnement du processus Java. Ne pas mettre une vraie clé dans un fichier `.env.example`.

## Authentification par session

L'API utilise Spring Security et des sessions HTTP, pas de JWT. Les mots de passe sont stockés sous forme de hash
BCrypt. Les réponses d'authentification et les DTO utilisateur ne contiennent ni mot de passe ni hash.

| Méthode | Chemin | Accès | Opération |
| --- | --- | --- | --- |
| `GET` | `/api/auth/csrf` | Public | Initialise et retourne le jeton CSRF pour le client SPA |
| `POST` | `/api/auth/login` | Public + CSRF | Authentifie `{ "email": "...", "password": "..." }` et ouvre une session |
| `GET` | `/api/auth/me` | Authentifié | Retourne le compte de la session |
| `POST` | `/api/auth/logout` | Authentifié + CSRF | Invalide la session |
| `POST` | `/api/admin/users` | `ADMIN` + CSRF | Crée un compte `USER` ou `TECHNICIAN` |
| `GET` | `/api/admin/users/{id}` | `ADMIN` | Récupère un compte géré |

Il n'existe pas d'inscription publique. Seul un administrateur connecté peut provisionner les comptes `USER` et
`TECHNICIAN`; la création d'autres `ADMIN` par cette API est interdite. Le premier administrateur est créé par le
mécanisme interactif décrit ci-dessous.

### Flux d'une SPA

1. Appeler `GET /api/auth/csrf` avec les cookies activés (`credentials: "include"`). La réponse contient `headerName`
   et `token`; le serveur pose aussi le cookie `XSRF-TOKEN`.
2. Envoyer ce cookie et le jeton dans l'en-tête `X-XSRF-TOKEN` pour `POST /api/auth/login`.
3. La connexion change l'identifiant de session et invalide le jeton CSRF précédent. Rappeler `/api/auth/csrf`,
   puis conserver le cookie `JSESSIONID` pour les requêtes suivantes.
4. Envoyer de nouveau le cookie CSRF et `X-XSRF-TOKEN` pour chaque requête non sûre (`POST`, `PUT`, `PATCH`).
   La déconnexion est elle aussi protégée contre CSRF.

Le cookie de session est `HttpOnly`, `SameSite=Lax`; seul le cookie CSRF est lisible par JavaScript. Pour la
production HTTPS, définir `ASSISTIA_COOKIE_SECURE=true`. Configurer `ASSISTIA_FRONTEND_ORIGIN` avec l'origine
exacte de la SPA, sans joker (plusieurs origines peuvent être séparées par des virgules). CORS autorise les
credentials et uniquement les méthodes/en-têtes utilisés par l'API.

### Initialiser le premier administrateur

Après le démarrage de l'application et l'application des migrations, lancer le mode bootstrap dans un terminal
interactif :

```sh
docker compose up -d --build backend
docker compose exec -it backend java -jar /app/app.jar --assistia.bootstrap-admin
```

La première commande reconstruit et recrée le conteneur backend avec le correctif courant; elle ne supprime pas les
données SQL Server. La seconde lance le CLI interactif dans ce conteneur. Saisir le mot de passe aux invites : ne pas
le passer en argument ni l'inscrire dans une variable de commande.

En exécution locale, construire le JAR puis lancer la même option en ayant configuré les variables de connexion
SQL Server :

```sh
cd backend
mvn package
java -jar target/assistia-backend-0.0.1-SNAPSHOT.jar --assistia.bootstrap-admin
```

Le mode n'expose pas de port HTTP et demande interactivement l'adresse, le nom et deux saisies du mot de passe
(12 caractères minimum); le mot de passe n'est ni un argument de processus ni une valeur codée en dur. Il refuse
de créer un second administrateur. Le compte `system@assistia.local` préservé par V2 reste un compte technique
sans hash et ne peut pas se connecter, malgré sa valeur historique `ADMIN`.

La migration V3 ajoute `password_hash` nullable afin de préserver les comptes déjà présents sans mot de passe.
Flyway l'applique normalement au démarrage; V1 et V2 ne doivent pas être modifiées ni rejouées manuellement.
Les comptes existants sans hash ne peuvent pas se connecter. L'API admin ne remplace pas encore les mots de passe
d'un compte existant; un flux de réinitialisation devra être ajouté si cela devient nécessaire.

## Autorisations des tickets

Tous les endpoints métier requièrent une session authentifiée. Les contrôles sont faits côté serveur; envoyer un
`creatorId` ou un `role` dans le JSON ne modifie jamais l'identité ni les droits du principal.

| Rôle | Permissions |
| --- | --- |
| `USER` | Liste et consulte uniquement ses tickets; crée pour son propre compte; modifie le titre et la description de ses tickets. Le statut et la priorité à la création sont fixés par le serveur (`OPEN`, `MEDIUM`); la catégorie, le statut, la priorité et l'assignation ne sont pas modifiables par ce rôle. Une ressource appartenant à un autre utilisateur répond `404`. |
| `TECHNICIAN` | Consulte et modifie tous les tickets; change leur statut/priorité et assigne des techniciens existants. |
| `ADMIN` | Dispose des permissions ticket de gestion et peut provisionner des utilisateurs/techniciens. La création d'un autre administrateur reste réservée au bootstrap explicite. |

Les endpoints `PATCH /api/tickets/{id}/status`, `PATCH /api/tickets/{id}/priority` et
`PATCH /api/tickets/{id}/assignment` exigent `TECHNICIAN` ou `ADMIN`. La liste filtre toujours par propriétaire
pour un rôle `USER`, même lorsque les filtres `status` et `priority` sont employés.

## API tickets

| Méthode | Chemin | Opération |
| --- | --- | --- |
| `POST` | `/api/tickets` | Créer un ticket (`201 Created`, en-tête `Location`) |
| `GET` | `/api/tickets` | Lister; filtres facultatifs `status` et `priority` |
| `GET` | `/api/tickets/{id}` | Récupérer un ticket |
| `PUT` | `/api/tickets/{id}` | Modifier les champs autorisés selon le rôle |
| `PATCH` | `/api/tickets/{id}/status` | Modifier le statut (`TECHNICIAN`/`ADMIN`) |
| `PATCH` | `/api/tickets/{id}/priority` | Modifier la priorité (`TECHNICIAN`/`ADMIN`) |
| `PATCH` | `/api/tickets/{id}/assignment` | Assigner un technicien (`TECHNICIAN`/`ADMIN`) |

Les requêtes et réponses utilisent des DTO et les valeurs d'enum sont les noms Java (par exemple `IN_PROGRESS`,
`HIGH`, `VPN`). Les erreurs d'authentification sont `401`, les droits insuffisants `403`, les données invalides
`400`, et une ressource inexistante ou non visible `404`; les réponses d'erreur ne contiennent ni stack trace ni
détail SQL.

## Documentation de connaissances

Les routes `/api/knowledge-documents/**` sont réservées aux rôles `TECHNICIAN` et `ADMIN`; toutes les requêtes
non sûres exigent un jeton CSRF.

| Méthode | Chemin | Opération |
| --- | --- | --- |
| `POST` | `/api/knowledge-documents` | Importer et préparer une version candidate |
| `POST` | `/api/knowledge-documents/{id}/versions/{version}/publish` | Publier une candidate prête |
| `POST` | `/api/knowledge-documents/{id}/archive` | Archiver logiquement le document |
| `POST` | `/api/knowledge-documents/search` | Rechercher des fragments documentaires par similarité |

Une version ne peut être publiée que si son manifeste de fragments correspond exactement aux fragments enregistrés,
si leurs positions sont continues et si tous leurs embeddings sont valides et conformes au modèle configuré. La
publication met à jour atomiquement la version courante, le statut `INDEXED` et l'audit (`published_at`,
`published_by_id`). Les versions précédentes et leurs fragments sont conservés.

La recherche reçoit `question` et une `limit` facultative (défaut 5, maximum 20). Elle utilise l'embedding de la
question avec le même format d'entrée que les fragments, puis SQL Server `VECTOR_DISTANCE('cosine', ...)`. Seuls
les fragments d'un document non archivé dont le statut est `INDEXED` et dont la version correspond à
`current_version` sont admissibles; le modèle et la dimension d'embedding doivent également correspondre à la
configuration. Les résultats incluent la distance cosine, les identifiants document/version/fragment, le nom du
fichier versionné et les métadonnées de source réellement disponibles. Une liste vide signifie qu'aucun résultat
admissible n'a été trouvé; l'absence du fournisseur d'embeddings renvoie `503`. Cette route ne génère pas de réponse
par LLM.

## Outbox transactionnelle vers n8n

Lorsqu'un ticket est créé, `TicketService.createTicket` enregistre aussi un événement `ticket.created` dans
`outbox_events`, dans la même transaction que le ticket. Un échec d'insertion annule les deux. L'événement contient
un UUID stable (`eventId`), le type d'agrégat et son identifiant, ainsi qu'un JSON versionné avec l'identifiant du
ticket, sa catégorie, sa priorité et son statut. Le titre, la description, les pièces jointes et l'identité du
créateur ne sont pas transmis.

La migration Flyway V10 crée la table. Le cycle de vie est `PENDING` → `PROCESSING` → `PUBLISHED`, ou retour à
`PENDING` après échec jusqu'à `FAILED` après la limite configurée. `locked_until` permet de reprendre les
réservations après l'arrêt d'un processus; `claim_token` empêche un ancien worker de modifier une réservation
reprise. SQL Server réserve un événement par transaction courte; le webhook est appelé après le commit, sans
transaction SQL ouverte. Les workers d'instances différentes partagent la réservation SQL.

La publication est désactivée par défaut; l'application et les créations de tickets fonctionnent sans n8n. Les
événements restent alors en attente et seront publiés si la fonctionnalité est activée ultérieurement. Pour
l'activer, configurer dans l'environnement du backend une URL de webhook accessible depuis le conteneur et un secret
aléatoire distinct de `ASSISTIA_N8N_API_KEY`. En production, utiliser HTTPS; une URL HTTP n'est adaptée qu'à un
réseau local/de conteneurs de confiance. Exemple de génération locale d'un secret (ne pas inscrire sa sortie dans
Git ni dans un rapport) :

```sh
openssl rand -hex 32
```

| Variable | Défaut | Rôle |
| --- | --- | --- |
| `ASSISTIA_OUTBOX_ENABLED` | `false` | Active uniquement le worker HTTP; les événements sont toujours enregistrés |
| `ASSISTIA_OUTBOX_WEBHOOK_URL` | vide | URL du webhook sortant n8n |
| `ASSISTIA_OUTBOX_HMAC_SECRET` | vide | Secret HMAC dédié, obligatoire si la publication est activée (32 octets minimum) |
| `ASSISTIA_OUTBOX_POLL_INTERVAL_MS` | `1000` | Délai fixe entre les cycles |
| `ASSISTIA_OUTBOX_BATCH_SIZE` | `10` | Maximum d'événements traités par cycle; chaque événement est réservé juste avant son envoi |
| `ASSISTIA_OUTBOX_MAX_ATTEMPTS` | `10` | Nombre maximal de tentatives de livraison |
| `ASSISTIA_OUTBOX_RESERVATION_SECONDS` | `120` | Durée d'une réservation avant récupération automatique |
| `ASSISTIA_OUTBOX_CONNECT_TIMEOUT_MS` | `2000` | Timeout de connexion HTTP |
| `ASSISTIA_OUTBOX_READ_TIMEOUT_MS` | `5000` | Timeout de lecture HTTP |

Si l'activation est demandée sans URL valide ou sans secret conforme, le démarrage échoue explicitement. Les
timeouts cumulés doivent rester inférieurs à la durée de réservation. Les erreurs HTTP non 2xx et erreurs réseau
sont retentées avec un délai exponentiel de 5 secondes, plafonné à une heure; `last_error` ne conserve que le code
HTTP ou la classe d'erreur, jamais le corps de réponse ou le secret. Les événements `FAILED` n'ont pas encore
d'interface de rejeu; ils nécessitent une procédure opérationnelle contrôlée.

Contrat envoyé (`Content-Type: application/json`) :

```json
{
  "eventId": "c9db8d73-8163-4f20-86d5-3ef189e8a7a5",
  "eventType": "ticket.created",
  "eventVersion": 1,
  "occurredAt": "2026-12-05T12:00:00Z",
  "data": {
    "ticketId": 123,
    "category": "NETWORK",
    "priority": "MEDIUM",
    "status": "OPEN"
  }
}
```

Chaque tentative ajoute `X-AssistIA-Event-Timestamp` (secondes Unix) et
`X-AssistIA-Signature: v1=<hex>`. La signature est HMAC-SHA-256 du texte
`timestamp + "." + corps HTTP brut UTF-8`; le secret n'est jamais envoyé. Le workflow n8n devra vérifier la
signature sur les octets bruts, rejeter les timestamps hors d'une fenêtre courte, comparer la signature en temps
constant et dédupliquer durablement par `eventId`. Cette valeur peut aussi servir de `Idempotency-Key` pour
`POST /api/integration/tickets/{ticketId}/analyses`.

La livraison est **au moins une fois**, jamais exactement une fois: si le webhook accepte l'événement mais que
l'application s'arrête avant le marquage `PUBLISHED`, il peut être envoyé à nouveau. Un HTTP 2xx confirme seulement
l'acceptation du webhook, pas l'achèvement du workflow n8n. Les événements publiés ne sont pas encore purgés; une
politique de rétention et un mécanisme opérateur de rejeu restent à définir avant une exploitation durable à grande
échelle. L'API technique actuelle ne permet pas à n8n de relire un ticket complet; le contrat minimal évite donc
d'inclure des données de ticket qui ne sont pas nécessaires au déclenchement.
