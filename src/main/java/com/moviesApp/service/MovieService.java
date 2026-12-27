package com.moviesApp.service;

import com.moviesApp.entities.Movie;
import org.neo4j.driver.types.Node;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Service
public class MovieService {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;
    private static final int MIN_REVIEWS_TO_RECOMMEND = 3;

    private final Neo4jService neo4j;

    @Value("${omdb.api.key:}")
    private String omdbApiKey;

    public MovieService(Neo4jService neo4j) {
        this.neo4j = neo4j;
    }

    public List<Movie> getAllMovies() {
        return getAllMovies(DEFAULT_LIMIT);
    }

    /** Movies whose title contains {@code title}, with or without reviews. */
    public List<Map<String, Object>> searchByTitle(String title) {
        String query = "MATCH (m:Movie) WHERE toLower(m.movieTitle) CONTAINS toLower($title) " +
                "RETURN m.movieId AS movieId, m.movieTitle AS movieTitle " +
                "ORDER BY movieTitle LIMIT 10";

        return neo4j.queryList(query, Map.of("title", title.trim()), r -> r.asMap());
    }

    /**
     * Up to three reviewed movies outside {@code movieIds} whose genres are the most common among those
     * movies. Movies with fewer than {@value #MIN_REVIEWS_TO_RECOMMEND} reviews are never recommended.
     */
    public List<Map<String, Object>> recommendByGenre(List<String> movieIds) {
        String query = "MATCH (l:Movie)-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g:Genre) " +
                "WHERE l.movieId IN $movieIds " +
                "WITH g, count(DISTINCT l) AS weight " +
                "MATCH (m:Movie)-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g) " +
                "WHERE NOT m.movieId IN $movieIds " +
                "AND count { (m)<-[:MOVIES]-(:Review) } >= $minReviews " +
                "WITH DISTINCT m, g, weight " +
                "WITH m, sum(weight) AS score " +
                "ORDER BY score DESC, m.movieTitle LIMIT 3 " +
                "RETURN m.movieId AS movieId, m.movieTitle AS movieTitle";

        return neo4j.queryList(query,
                Map.of("movieIds", movieIds, "minReviews", MIN_REVIEWS_TO_RECOMMEND), r -> r.asMap());
    }

    /** Genres of the reviewed movies with how many movies have each, most common first. */
    public List<Map<String, Object>> getGenres() {
        String query = "MATCH (m:Movie)<-[:REVIEWED_FROM_CSV]-(u:UserReview) " +
                "WHERE u.rating IS NOT NULL " +
                "WITH DISTINCT m " +
                "MATCH (m)-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g:Genre) " +
                "RETURN g.genreName AS genre, count(DISTINCT m) AS movies " +
                "ORDER BY movies DESC, genre";

        return neo4j.queryList(query, Map.of(), r -> Map.of(
                "genre", r.get("genre").asString(),
                "movies", r.get("movies").asLong()));
    }

    /** Returns up to {@code limit} movies; the limit is clamped to 1..{@link #MAX_LIMIT}. */
    public List<Movie> getAllMovies(int limit) {
        return getAllMovies(limit, null);
    }

    /**
     * Like {@link #getAllMovies(int)}, but only movies that have the genre {@code genre}. A null, blank
     * or "all" genre means no filter. The filter runs in the query, before the limit.
     */
    public List<Movie> getAllMovies(int limit, String genre) {
        int effectiveLimit = Math.max(1, Math.min(limit, MAX_LIMIT));
        String genreFilter = genre == null || genre.isBlank() || genre.equalsIgnoreCase("all") ? "" : genre.trim();

        String query = "MATCH (m:Movie)<-[:REVIEWED_FROM_CSV]-(u:UserReview) " +
                "WHERE u.rating IS NOT NULL " +
                "WITH DISTINCT m " +
                "MATCH (m:Movie)-[MOVIES]->(mg:MovieGenre)-[GENRES]->(g:Genre) " +
                "WITH m, collect(g) AS genres " +
                "WHERE $genre = '' OR any(x IN genres WHERE toLower(x.genreName) = toLower($genre)) " +
                "MATCH (m:Movie)<-[:MOVIES]-(r:Review)" +
                "WITH avg(r.rating) AS averageRating, m, genres " +
                "RETURN m, genres[0] AS g0, genres[1] AS g1, genres[2] AS g2, averageRating " +
                "LIMIT $limit";

        Map<String, List<String>> directors = peopleByMovie("MovieDirector", "DIRECTORS", "Director", "directorName");
        Map<String, List<String>> actors = peopleByMovie("MovieActor", "ACTORS", "Actor", "actorName");

        return neo4j.queryList(
                query,
                Map.of("limit", effectiveLimit, "genre", genreFilter),
                r -> {
                    Node movieNode = r.get("m").asNode();
                    Node genre0 = r.get("g0").isNull() ? null : r.get("g0").asNode();
                    Node genre1 = r.get("g1").isNull() ? null : r.get("g1").asNode();
                    Node genre2 = r.get("g2").isNull() ? null : r.get("g2").asNode();
                    Number avRating = r.get("averageRating").asNumber();
                    Movie movie = new Movie();
                    movie.setId(movieNode.get("id").asString());
                    movie.setDuration(movieNode.get("duration").asString());
                    movie.setGenre0(genre0.get("genreName").asString());
                    if (genre1 != null) {
                        movie.setGenre1(genre1.get("genreName").asString());
                    }
                    if (genre2 != null) {
                        movie.setGenre2(genre2.get("genreName").asString());
                    }
                    movie.setMovieId(movieNode.get("movieId").asString());
                    movie.setMovieTitle(movieNode.get("movieTitle").asString());
                    movie.setPlotSummary(movieNode.get("plotSummary").asString());
                    movie.setAverageRating(avRating);
                    String key = titleKey(movie.getMovieTitle());
                    movie.setDirectors(directors.getOrDefault(key, List.of()));
                    movie.setActors(actors.getOrDefault(key, List.of()));
                    return movie;
                });
    }

    /**
     * Directors or actors per movie. The import linked them to movies by a title slug ("The_Godfather:_Part_II"),
     * not by movie id, so the result is keyed by {@link #titleKey(String)}, which ignores case and punctuation.
     */
    private Map<String, List<String>> peopleByMovie(String junction, String relation, String person, String nameProperty) {
        String query = "MATCH (j:" + junction + ")-[:" + relation + "]->(p:" + person + ") " +
                "RETURN j.`:START_ID(Movie)` AS slug, p." + nameProperty + " AS name ORDER BY name";
        Map<String, List<String>> byMovie = new LinkedHashMap<>();
        neo4j.queryList(query, Map.of(), r -> {
            String slug = r.get("slug").asString(null);
            String name = r.get("name").asString(null);
            if (slug != null && name != null) {
                byMovie.computeIfAbsent(titleKey(slug), k -> new ArrayList<>()).add(name.replace('_', ' ').strip());
            }
            return name;
        });
        return byMovie;
    }

    /** A title or title slug reduced to its lower-case letters and digits, so both spellings compare equal. */
    static String titleKey(String title) {
        return title == null ? "" : title.toLowerCase().replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /**
     * Replaces every movie duration that is not a runtime (the import put the tail of the plot summary there)
     * with the runtime OMDb has for the movie. Movies that already have a valid duration are left alone, so it
     * can be run again safely.
     */
    public Map<String, Object> refreshDurations() {
        return refreshDurations(this::omdbRuntime);
    }

    Map<String, Object> refreshDurations(Function<String, String> runtimeOf) {
        List<Map<String, Object>> movies = neo4j.queryList(
                "MATCH (m:Movie) WHERE m.movieId IS NOT NULL RETURN m.movieId AS movieId, m.duration AS duration",
                Map.of(),
                r -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("movieId", r.get("movieId").asString());
                    row.put("duration", r.get("duration").isNull() ? "" : r.get("duration").asString());
                    return row;
                });

        List<Map<String, Object>> updated = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        int alreadyValid = 0;
        for (Map<String, Object> movie : movies) {
            String movieId = (String) movie.get("movieId");
            if (MovieDuration.looksLikeDuration((String) movie.get("duration"))) {
                alreadyValid++;
                continue;
            }
            try {
                String duration = MovieDuration.fromOmdbRuntime(runtimeOf.apply(movieId));
                if (duration == null) {
                    failed.add(Map.of("movieId", movieId, "reason", "OMDb has no runtime for this movie"));
                    continue;
                }
                neo4j.querySingle("MATCH (m:Movie {movieId: $movieId}) SET m.duration = $duration RETURN m.movieId AS movieId",
                        Map.of("movieId", movieId, "duration", duration), r -> r.get("movieId").asString());
                updated.add(Map.of("movieId", movieId, "duration", duration));
            } catch (Exception e) {
                failed.add(Map.of("movieId", movieId, "reason", String.valueOf(e.getMessage())));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checked", movies.size());
        result.put("alreadyValid", alreadyValid);
        result.put("updated", updated);
        result.put("failed", failed);
        return result;
    }

    private String omdbRuntime(String movieId) {
        try {
            if (omdbApiKey == null || omdbApiKey.isBlank()) {
                throw new IllegalStateException("omdb.api.key is not set");
            }
            String url = "https://www.omdbapi.com/?i=" + URLEncoder.encode(movieId, StandardCharsets.UTF_8)
                    + "&apikey=" + URLEncoder.encode(omdbApiKey, StandardCharsets.UTF_8);
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder().uri(URI.create(url)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("OMDb answered " + response.statusCode());
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> body = new ObjectMapper().readValue(response.body(), Map.class);
            if (!"True".equals(body.get("Response"))) {
                throw new IllegalStateException("OMDb: " + body.get("Error"));
            }
            Object runtime = body.get("Runtime");
            return runtime == null ? null : runtime.toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("OMDb request failed: " + e.getMessage(), e);
        }
    }

}
