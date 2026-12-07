package com.weeklyroster.rosterimport.repository;

import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for staged historical roster import batches.
 */
@Repository
public interface HistoricalImportRepository extends JpaRepository<HistoricalImportBatch, Long> {

    Optional<HistoricalImportBatch> findByBatchCode(String batchCode);

    List<HistoricalImportBatch> findBySourceSha256OrderByUploadedAtDesc(String sourceSha256);

    List<HistoricalImportBatch> findBySourceSha256AndStatusInOrderByUploadedAtDesc(
            String sourceSha256, Collection<ImportBatchStatus> statuses);

    boolean existsBySourceSha256AndStatus(String sourceSha256, ImportBatchStatus status);

    List<HistoricalImportBatch> findAllByOrderByUploadedAtDesc();

    Page<HistoricalImportBatch> findAllByOrderByUploadedAtDesc(Pageable pageable);

    Page<HistoricalImportBatch> findByStatusOrderByUploadedAtDesc(ImportBatchStatus status, Pageable pageable);
}
