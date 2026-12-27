# SK Movies Backend — Claude Spec

## Project Overview

Spring Boot 3.5 REST API backend for a movie recommendation system. Java 17, Maven. Primary DB is Neo4j (graph), with MongoDB configured but unused.

## Architecture

```
src/main/java/com/moviesApp/
├── skMoviesApp.java          # Entry point
├── controllers/              # REST layer
├── service/                  # Business logic
├── entities/                 # Domain models (User, Movie, Comment)
├── config/                   # Neo4jConfig, CorsConfig
└── model/                    # Status enum
```

## Domain Entities

- **Movie**: `movieId`, `movieTitle`, `duration`, `genre0/1/2`, `plotSummary`, `averageRating`
- **User**: `userId`, `numberOfReviews`
- **Comment** (review): `userId`, `movieId`, `rating`, `reviewText`, `reviewSummary`, `reviewDate`, `isSpoiler`

## Services

| Service | Responsibility |
|---------|---------------|
| `Neo4jService` | Generic Cypher query abstraction (`queryList`, `querySingle`, `exists`) |
| `MovieService` | Movie listing with aggregated ratings/genres |
| `UserService` | User listing, similarity search and explanation |
| `ReviewSimilarityService` | Review-summary embeddings and user similarity |
| `CommentsService` | CRUD for reviews by movie or user |

## REST Endpoints

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/getAllMovies` | Top 20 movies |
| GET | `/getAllUsers` | Top 20 users by review count |
| GET | `/getAllComments` | Comments for hardcoded movie `tt0110912` |
| GET | `/comments/movie/{movieId}` | Comments for a movie |
| GET | `/comments/user/{userId}` | Comments by a user |
| POST | `/createRatingsEmbedding3` | Embed one user's review summaries |
| GET | `/similar` | Find similar users via cosine similarity |

## Key External Integrations

- **Neo4j AuraDB**: Graph store. Bolt protocol. Env vars: `NEO4J_URI`, `NEO4J_USER`, `NEO4J_PASSWORD`.
- **Jina AI** (`https://api.jina.ai/v1/embeddings`): Generates 1024-dimension text embeddings from movie titles/plots. Key comes from the `JINA_API_KEY` env var.

## Neo4j Graph Relationships

- `REVIEWED_FROM_CSV` — user reviewed a movie

## Embedding Pipeline (review summaries)

The graph holds 10 users x 10 movies (every user reviewed every movie) plus the made-up `test_user`.
Similarity depends only on what a user wrote about each movie, never on the user name.

1. `ReviewText.forReview` builds "Title: summary (opinion)"; the opinion word comes from the rating.
2. `ReviewSimilarityService.embedUser` embeds those texts and the bare titles in one Jina request and stores
   `summaryEmbedding` (review vector minus title vector) and `embeddedText` on each Review node.
3. User similarity = mean of the per-movie cosine over the shared movies (`SummarySimilarity`).
4. `GET /similar` ranks users, `GET /similar/explain` returns `sharedMovies` with summaries and per-movie cosine
   (cached in Postgres `kg_cache`, key prefix `v3|`). `RatingMatch` adds the rating-based score.
5. `POST /createRatingsEmbedding3?userId=` (re)builds one user; `test_user` creation embeds automatically.
6. Jina token use is logged per feature (`JinaUsage`, feature `review-summary`).

## Environment Variables

```
NEO4J_URI
NEO4J_USER
NEO4J_PASSWORD
MONGODB_URI          # configured but unused
MONGODB_DATABASE
JINA_API_KEY         # Jina embeddings (review summaries, KnowledgeService, posters); required
TRIPLY_TOKEN         # optional; enables TriplyDB mirror of knowledge graphs (TriplyService)
TRIPLY_ACCOUNT       # default Kharkovchenko
TRIPLY_DATASET       # default sk-knowledge (auto-created, one named graph per knowledge-base label)
```

## Knowledge-base Build stage (queue)

`POST /knowledge/ontology/{label}/populate` starts a build: `KgBuildService.start` checks the approved
stages, writes vocabulary and chunk nodes, creates one `kg_build_chunk` row per chunk and publishes one
`KgChunkJob` per chunk to RabbitMQ. `KgBuildConsumer` extracts (LLM) and writes triples to Neo4j.
A failed chunk goes to `kg.extract.retry` (TTL, then back to `kg.extract`) up to `MAX_ATTEMPTS`, then it is
marked FAILED and the job is parked in `kg.extract.dlq`. The consumer that finishes the last chunk publishes
`KgFinalizeJob` (embed, reconcile, publish ontology). The SSE response only reads the `kg_build` row.

Monitor (`kg_build`: status, total/done/failed chunks, accepted/rejected triples):

- `GET /knowledge/builds?label=` list, `GET /knowledge/builds/{id}` detail with failed chunks and errors
- `GET /knowledge/builds/{id}/stream` re-attach to a running build
- `POST /knowledge/builds/{id}/resume` republish stuck work, `POST /knowledge/builds/{id}/retry-failed`
- Micrometer counter `kg.build.chunks{result=done|retried|failed}`

Env: `KG_BUILD_EXTRACT_CONCURRENCY` (default 2, keep small: Hikari pool and Neo4j connections are limited),
`KG_BUILD_RETRY_DELAY_MS` (default 15000; fixed when the queue is created).

## Known Issues / Tech Debt

- `getAllComments` has a hardcoded movie ID (`tt0110912`)
- MongoDB dependency is configured but not used

## CORS

Allows origins:
- `https://*.vercel.app` (production frontend)
- `http://localhost:*` (local dev)

## Git Workflow

For every task that involves code changes:
1. Create a feature branch: `git checkout -b feature/<short-kebab-description>`
2. Make all changes on that branch
3. Commit the changes with a descriptive message
4. Push the branch: `git push -u origin feature/<short-kebab-description>`

Do this **before** making any file edits. Never commit directly to `main`.