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
| Vector search | pgvector (`<=>` cosine distance on `bike_embeddings`) | Retrieval for the knowledge chat | `BikeEmbeddingRepository` |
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

## Neo4j graph references

Example graph projects used as a reference for the data model and queries:

- <https://github.com/neo4j-graph-examples/recommendations>
- <https://github.com/iftahro/Neo4NBA/tree/master>

## Endpoints

GET
localhost:8080/getAllUsers
localhost:8080/getMoviesByActor
localhost:8080/78/comments
localhost:8080/getMoviesNamesByActor
localhost:8080/getMoviesByActor

POST
localhost:8080/createUser
{
    "username": "user 2"
}
localhost:8080/78/comments
{
    "content": "content 123456",
    "userId": "69382d86d2e2570e1da11a9b"
}