package com.org.dos.support.repository;

import com.org.dos.support.entity.SlaPolicyDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SlaPolicyDocumentRepository extends JpaRepository<SlaPolicyDocument, Long> {

    Optional<SlaPolicyDocument> findFirstByActiveTrueOrderByUploadedAtDesc();

    List<SlaPolicyDocument> findAllByOrderByVersionNumberDesc();

    @Query("SELECT COALESCE(MAX(d.versionNumber), 0) FROM SlaPolicyDocument d")
    int findMaxVersionNumber();
}
