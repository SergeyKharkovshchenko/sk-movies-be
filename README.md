# SK Movies Backend

A Spring Boot 3.5 REST API backend for a movie recommendation system, built with Java 17 and Maven.
It uses Neo4j (graph database) to store movies, users, and reviews, and integrates with Jina AI to generate embeddings for personalized user similarity search.
The API exposes endpoints for browsing movies, managing reviews, and finding similar users based on their viewing and rating history.

## Technologies: what is used, how and where

| Area | Technology | How it is used | Where |
|------|-----------|----------------|-------|
| Language, framework | Java 17, Spring Boot 3.5, Maven (wrapper `mvnw`) | REST API (Spring Web), validation, Actuator health endpoint | `controllers/`, `service/`, `pom.xml` |
| Movie graph | Neo4j Aura (Bolt), Spring Data Neo4j driver | Movies, genres, users, reviews. Cypher through one thin wrapper (`queryList`, `querySingle`, `exists`) that records a Micrometer observation per query | `Neo4jService`, `config/Neo4jConfig` |
| Knowledge graphs | A second Neo4j instance | Imported knowledge bases (`KGNode` per entity); the live movie graph is also shown there as the `movies` base | `KnowledgeService`, `KnowledgeEditorService`, `MovieGraphKnowledgeService` |
| Relational store | PostgreSQL via Spring Data JPA / Hibernate (`ddl-auto=update`), HikariCP with a small pool | Response cache, knowledge-base text chunks and vectors, build/draft state, poster embeddings | `entities/`, `repositories/`, `application.properties` |
| Vector search | pgvector (`<=>` cosine distance on `knowledge_embeddings`, formerly `bike_embeddings`) | Retrieval for the knowledge chat | `KnowledgeEmbeddingRepository` |
| Embeddings | Jina AI: `jina-embeddings-v5-text-small` (1024 dims) for text, `jina-clip-v2` for posters | Review-summary embeddings for user similarity, knowledge-base search, poster similarity. Every call logs its token use per feature | `ReviewSimilarityService`, `JinaReviewTextEmbedder`, `PosterEmbeddingService`, `rag/JinaUsage` |
| LLM | OpenAI chat models (`gpt-4o-mini` for design and chat, `gpt-4.1-nano` for extraction; both configurable) | Suggesting ontologies and sections, extracting triples, answering questions over a knowledge base | `rag/OpenAiService`, `Ontology*Service` |
| External data | OMDb, PageSpeed Insights, Wikidata, TriplyDB | Movie durations and plots, performance page, IRI suggestions, optional mirror of knowledge graphs | `MovieService`, `PageSpeedService`, `KnowledgeEditorService`, `TriplyService` |
| Messaging | RabbitMQ (TLS) via Spring AMQP | Knowledge-base build queue (below) and poster-embedding jobs | `messaging/` |
| Caching | Spring Cache with Caffeine (memory) and PostgreSQL (persistent) | See "Caching" below | `com/cache/`, `@Cacheable` services |
| Observability | Micrometer, OpenTelemetry (OTLP push), Grafana Cloud, Google Cloud Logging | Metrics and traces pushed to Grafana when `GRAFANA_OTLP_ENABLED=true`; the Performance page reads them back from Grafana Prometheus and Tempo; a `kg.build.chunks` counter for the build queue | `GrafanaMetricsService`, `GrafanaTracesService`, `LoggingService` |
| Tests | JUnit 5, Mockito (`spring-boot-starter-test`) | See "Tests" below | `src/test/java` |
| Packaging | Docker (multi-stage: Maven build, then a slim Java 21 JRE image listening on `$PORT`) | Deployed as a container; the frontend (Vercel) is separate | `Dockerfile` |
| Automation | GitHub Actions | See "Pipelines" below | `.github/workflows/` |

### Caching

- **Caffeine, in memory:** `parentChildRelationsCache`, 200 entries, 5 s TTL, values compressed above 1 KB (`CompressedCaffeineCache`). It protects Neo4j from repeated reads of the same relation lists.
- **PostgreSQL, persistent (24 h TTL, survives restarts):** `suggestGraph` and `suggestSections` (they save paid LLM calls) and `similarityExplain` (the per-movie user comparison, key `v3|userId|otherUserId`). `PostgresCache` is a Spring `Cache` backed by the `kg_cache` table. `similarityExplain` is evicted whenever a user's review embeddings are rebuilt.
- `CacheTypeResolver` says which type a cached value deserializes to.
- HTTP static assets are cached at the CDN on the frontend side; not covered here.

### RabbitMQ

- **Knowledge-base build:** `POST /knowledge/ontology/{label}/populate` writes the vocabulary, creates one `kg_build_chunk` row per text chunk and publishes one `KgChunkJob` per chunk to a direct exchange. `KgBuildConsumer` (default 2 consumers, `KG_BUILD_EXTRACT_CONCURRENCY`) asks the LLM for triples and writes the accepted ones to Neo4j.
- **Retries and dead letters:** a failed chunk goes to `kg.extract.retry` (TTL `KG_BUILD_RETRY_DELAY_MS`, then back to `kg.extract`) up to 3 attempts; after that it is marked FAILED and parked in `kg.extract.dlq`. Rejected messages are not requeued (`default-requeue-rejected=false`), and `prefetch=1` keeps one unacknowledged job per consumer.
- **Finish:** the consumer that completes the last chunk publishes a `KgFinalizeJob` (embed, reconcile, publish the ontology). The status (`kg_build`: counts of done, failed, accepted and rejected) is plain Postgres, so the SSE stream and the monitor endpoints (`/knowledge/builds`, `/resume`, `/retry-failed`) only read it.
- Poster embeddings run as their own job queue (`PosterEmbeddingJobPublisher` / `Consumer`).

### User similarity (review-summary embeddings)

Each review becomes the text "Title: summary (opinion word from the rating)"; the vector of the bare title is subtracted, so what remains is what the user said, not the movie. The user name is never embedded. Two users are compared movie by movie (cosine on each shared movie, then the mean); `RatingMatch` adds a rating-only score. The vectors are stored on the `Review` nodes (`summaryEmbedding`). Code: `ReviewText`, `SummarySimilarity`, `ReviewSimilarityService`, `UserService`.

### Tests

- `./mvnw test` runs about 160 JUnit 5 tests with Mockito, with no database, broker or network: `Neo4jService`, the embedder and other collaborators are mocked.
- Pure logic is kept in small classes so it can be tested directly: `ReviewText`, `SummarySimilarity`, `RatingMatch`, `GraphShape`, `KgEditRules`, `OntologyRules`, `MovieDuration`, `TestUserRules`.
- Services are tested against mocked collaborators: the build queue (`KgBuildServiceTest`), the caches (`UserServiceCacheTest`), the editors (`MovieGraphEditorServiceTest`, `KgEditRulesTest`), Grafana clients and others.
- To avoid disturbing a running dev server, run the tests in a copy of the project (without `target/` and `.env`).

### Pipelines

- **GitHub Actions** (`.github/workflows/`): `claude.yml` answers `@claude` in issues and pull requests; `claude-code-review.yml` is a manual (`workflow_dispatch`) review. There is no test workflow yet, so the tests run locally before a merge (`./mvnw test`).
- **Pull requests** go to `main` and are squash-merged; Vercel's preview check runs on them.
- **Deploy:** the container image is built from the `Dockerfile` and runs on a container host (Render); a merge does not always redeploy by itself.

## Earthquake data: where it is handled and where the pipeline lives

The earthquake page is a read-only view of a data warehouse that **a separate project fills**. This API never writes it.

```
USGS API --(Airflow, daily)--> OCI Object Storage (raw Parquet) --> PostgreSQL ods.fct_earthquake --> dm marts
                                                                                                        |
                                              GET /earthquakes/range, /earthquakes/daily  <-- this API  <-- sk-movies-fe /earthquakes
```

| Step | Where it is kept |
|------|------------------|
| Pipeline code (Airflow 3 DAGs, DDL, VM bootstrap) | Separate repository: [earthquake](https://github.com/SergeyKharkovshchenko/earthquake) (`dags/`, `deploy/`). Not part of this repo |
| Orchestration | Airflow in docker-compose on an OCI Always Free VM; pushing to the pipeline repo's `main` redeploys the DAGs through a GitHub webhook |
| Extract | `raw_from_api_to_s3`: one day of USGS events (CSV) per run, stored as Parquet in an OCI Object Storage bucket (S3-compatible API) |
| Load | `raw_from_s3_to_pg`: raw Parquet into `ods.fct_earthquake` in PostgreSQL; the day is deleted before insert, so re-runs do not duplicate rows |
| Transform | `fct_count_day_earthquake` and `fct_avg_day_earthquake`: daily count and average magnitude into the `dm` schema |
| Schedule | Daily at 05:00 Europe/Moscow, backfilled from 2025-05-01, one day per run |
| Serving (this repo) | `EarthquakeController` and `EarthquakeService` read `dm.fct_count_day_earthquake` and `dm.fct_avg_day_earthquake` with `JdbcTemplate`, over the same PostgreSQL connection the app already uses (`POSTGRES_URL`) |
| Display | `sk-movies-fe`: the Earthquakes page (`EarthquakeDaily.svelte`, charts and a table) |

How the API shapes the data (`EarthquakeService`):
- `GET /earthquakes/range` returns the first and last date present in either mart, so the page can bound its date inputs.
- `GET /earthquakes/daily?from=&to=` returns one row per date with `count` and `avgMag`. The two marts are loaded separately, so they are joined on date with a full outer join: a day missing from one mart comes back as `null`, never `0`, because "no data" and "zero earthquakes" are different things.
- The range is capped at 3660 days and `from`/`to` must be ISO dates; invalid input gives HTTP 400.

Credentials for the pipeline (Airflow connections `aiven_postgres` and `oci_s3`) live in Airflow, not in either repository.

## Neo4j graph references

Example graph projects used as a reference for the data model and queries:

- <https://github.com/neo4j-graph-examples/recommendations>
- <https://github.com/iftahro/Neo4NBA/tree/master>

## Endpoints

The API listens on port 8090 (`server.port`); the paths below are relative to it. Bodies are JSON.

### Movies, reviews, users

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/getAllMovies?limit=20&genre=` | Movies that have reviews, with genres, average rating, duration, directors and actors; optional genre filter |
| GET | `/movies/genres` | Genres with their movie counts |
| GET | `/movies/search?title=` | Movies whose title contains the text |
| GET | `/movies/recommended?movieIds=a,b` | Movies in the same genres as the given ones (at least 3 reviews each) |
| POST | `/movies/durations/refresh` | Repair durations from OMDb (idempotent; stops being useful once OMDb's daily quota is used) |
| GET | `/comments/movie/{movieId}` | Reviews of a movie (test_user included) |
| GET | `/comments/user/{userId}` | Reviews written by a user |
| GET | `/getAllComments` | Reviews of one fixed movie (`tt0110912`), kept for an old page |
| GET | `/getAllUsers` | Users with review counts (test_user included when it exists) |
| GET | `/posters`, `/poster/{movieId}` | Saved posters, one poster |
| GET | `/poster-embedding/{movieId}`, `/poster-similarity/{movieId}` | Embed a poster (Jina CLIP) and find similar posters |
| GET | `/relations` | Parent-child relations (cached 5 s) |

### User similarity

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/createRatingsEmbedding3?userId=` | Embed a user's review summaries (one vector per review) |
| GET | `/users/{userId}/embedding-status` | Whether every review of the user is embedded |
| GET | `/similar?userId=&limit=10` | Other users ranked by review-summary similarity, with the rating match |
| GET | `/similar/explain?userId=&otherUserId=` | Per-movie comparison: both summaries and ratings and how alike the reviews are (cached 24 h) |

### test_user (a made-up user to try the similarity features)

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/test-user` | Whether it exists and its reviews |
| GET | `/test-user/movies` | The movies it can review |
| GET | `/test-user/top-users?movieIds=a,b&limit=10` | The other users' ratings and review summaries for those movies |
| POST | `/test-user` | Create or replace it: `{"reviews": [{"movieId", "rating", "summary", "text"}]}`; its reviews are embedded straight away |
| DELETE | `/test-user` | Remove it and its reviews |

### Knowledge bases

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/knowledge/labels`, `/knowledge/status` | Existing knowledge bases (always includes the live `movies` graph) and their sizes |
| GET | `/knowledge/graph/{label}` | Nodes and edges of one base |
| GET | `/knowledge/graph/{label}/node?name=` | Details of one node |
| GET | `/knowledge/graph/{label}/hierarchy` | Parent-child pairs for the tree |
| DELETE | `/knowledge/{label}` | Delete an imported base (the live `movies` graph has no imported nodes, so there is nothing to delete) |
| POST | `/knowledge/import-csv` | Import tables from CSV files |
| POST | `/knowledge/suggest-graph`, `/knowledge/suggest-sections` | LLM suggestions for entities and sections (cached 24 h) |
| POST | `/knowledge/process-graph`, `/knowledge/process` | Build a graph from text (server-sent events) |
| POST | `/knowledge/compare-analyze` | Compare bases |
| POST | `/napoleon-chat` | Question answering over a base (retrieval + LLM) |
| DELETE | `/knowledge/cache`, `/knowledge/cache/{name}` | Clear the suggestion caches |

**Editor** (`/knowledge/editor/{label}/...`, the same for imported bases and for `movies`):
`GET node?name=`, `POST|PUT|DELETE relations`, `POST|PUT entities`, `PUT iri`, `PUT metadata`, `GET suggest/{relations|metadata|iri}?name=`. For `movies` the relations are `REVIEWED` and `HAS_GENRE`, and reviews are edited as properties (see "Technologies").

**Ontology pipeline** (`/knowledge/ontology/{label}`): `GET` overview, `GET|PUT /{stage}`, `POST /{stage}/propose`, `POST /{stage}/approve`, `POST /populate` (starts a build), `DELETE`.

**Build monitor** (`/knowledge/builds`): `GET` list (`?label=`), `GET /{id}`, `GET /{id}/chunks`, `GET /{id}/stream` (SSE), `POST /{id}/resume`, `POST /{id}/retry-failed`.

### Other

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/earthquakes/range`, `/earthquakes/daily?from=&to=` | Earthquake data for the earthquake page |
| GET | `/performance/pagespeed?url=&strategy=mobile` | PageSpeed Insights result checked against the performance budget |
| GET | `/performance/metrics/{panel}` | Grafana Prometheus series |
| GET | `/performance/traces/list/{kind}`, `/series/{panel}`, `/id/{traceId}` | Grafana Tempo traces |
| POST | `/logs`, GET `/test-gcp-logging` | Frontend log relay to Google Cloud Logging, and a test entry |
| GET | `/actuator/health` | Health check |
