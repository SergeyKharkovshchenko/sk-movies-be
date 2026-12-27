package com.moviesApp.service;

import java.util.List;
import java.util.Map;

import org.neo4j.driver.types.Node;

import org.springframework.stereotype.Service;

import com.moviesApp.entities.Comment;

@Service
public class CommentsService {

    private final Neo4jService neo4j;

    public CommentsService(Neo4jService neo4j) {
        this.neo4j = neo4j;
    }

    public List<Comment> getCommentsByMovieId(String movieId) {
        // The reviewer comes from the Review -> User link every review has (a made-up test_user has no
        // UserReview junction node, so going through that one would leave its reviews out).
        String query = "MATCH (m:Movie {movieId: $movieId})<-[:MOVIES]-(rv:Review)-[:`USERS_NEO4J.CSV`]->(u:User) "
                + "RETURN rv, m, u.userId AS userId ORDER BY userId LIMIT 20";

        return neo4j.queryList(
                query,
                Map.of("movieId", movieId),
                r -> {
                    Node commentNode = r.get("rv").asNode();
                    Node movieNode = r.get("m").asNode();
                    Comment comment = new Comment();
                    comment.setId(commentNode.get("reviewId").asString());
                    comment.setUserId(r.get("userId").asString());
                    // comment.setMovieId(commentNode.get("Movie_id").asString());
                    comment.setMovieTitle(movieNode.get("movieTitle").asString());
                    comment.setIsSpoiler(commentNode.get("isSpoiler").asBoolean());
                    comment.setRating(commentNode.get("rating").asInt());
                    comment.setReviewDate(commentNode.get("reviewDate").asString());
                    comment.setReviewSummary(commentNode.get("reviewSummary").asString());
                    comment.setReviewText(commentNode.get("reviewText").asString());
                    return comment;
                });
    }

    public List<Comment> getCommentsByUserId(String userId) {

        String query = "MATCH (m:Movie)<-[:MOVIES]-(rv:Review)-[:`USERS_NEO4J.CSV`]->(u:User {userId: $userId}) " +
                "RETURN m, rv, u.userId AS userId " +
                "LIMIT 20";

        return neo4j.queryList(
                query,
                Map.of("userId", userId),
                r -> {
                    Node commentNode = r.get("rv").asNode();
                    Node movieNode = r.get("m").asNode();
                    Comment comment = new Comment();
                    comment.setId(commentNode.get("reviewId").asString());
                    comment.setUserId(r.get("userId").asString());
                    comment.setMovieId(movieNode.get("movieId").asString());
                    comment.setMovieTitle(movieNode.get("movieTitle").asString());
                    comment.setIsSpoiler(commentNode.get("isSpoiler").asBoolean());
                    comment.setRating(commentNode.get("rating").asInt());
                    comment.setReviewDate(commentNode.get("reviewDate").asString());
                    comment.setReviewSummary(commentNode.get("reviewSummary").asString());
                    comment.setReviewText(commentNode.get("reviewText").asString());
                    return comment;
                });
    }

    public List<Comment> getAllComments() {
        String query = "MATCH (m:Movie {movieId: 'tt0110912'})<-[:REVIEWED_FROM_CSV]-(u:UserReview) RETURN u";

        return neo4j.queryList(
                query,
                Map.of(),
                r -> {
                    Node commentNode = r.get("c").asNode();
                    Comment comment = new Comment();
                    comment.setId(commentNode.get("id").asString());
                    comment.setUserId(commentNode.get(":START_ID(User)").asString());
                    comment.setMovieId(commentNode.get("Movie_id").asString());
                    comment.setIsSpoiler(commentNode.get("isSpoiler").asBoolean());
                    comment.setRating(commentNode.get("rating").asInt());
                    comment.setReviewDate(commentNode.get("reviewDate").asString());
                    comment.setReviewSummary(commentNode.get("reviewSummary").asString());
                    comment.setReviewText(commentNode.get("reviewText").asString());
                    return comment;
                });
    }

}
