package com.moviesApp.repositories;

import com.moviesApp.entities.MoviePosterEmbedding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MoviePosterEmbeddingRepository extends JpaRepository<MoviePosterEmbedding, String> {

    // Leaves out the image and embedding columns, which are large.
    @Query("select p.movieId as movieId, p.movieTitle as movieTitle from MoviePosterEmbedding p "
            + "where p.imageBase64 is not null order by p.createdAt")
    List<SavedPoster> findSavedPosters();

    interface SavedPoster {
        String getMovieId();

        String getMovieTitle();
    }
}
