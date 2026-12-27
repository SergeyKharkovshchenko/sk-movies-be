package com.moviesApp.service;

import com.moviesApp.entities.Movie;
import org.neo4j.driver.types.Node;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class MovieService {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;
    private static final int MIN_REVIEWS_TO_RECOMMEND = 3;

    private final Neo4jService neo4j;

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
                        movie.setGenre1(genre2.get("genreName").asString());
                    }
                    movie.setMovieId(movieNode.get("movieId").asString());
                    movie.setMovieTitle(movieNode.get("movieTitle").asString());
                    movie.setPlotSummary(movieNode.get("plotSummary").asString());
                    movie.setAverageRating(avRating);
                    return movie;
                });
    }

}
