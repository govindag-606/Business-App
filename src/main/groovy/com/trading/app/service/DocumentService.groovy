package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException

import com.trading.app.entity.Document
import com.trading.app.entity.DocumentKind
import com.trading.app.repository.DocumentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.UUID

@Service
@Transactional
class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class)
    private static final long MAX_FILE_SIZE = 5 * 1024 * 1024  // 5MB
    private static final Set<String> ALLOWED_TYPES = [
        'application/pdf', 'image/jpeg', 'image/png',
        'application/msword', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
        'application/vnd.ms-excel', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    ] as Set
    static final String DOCUMENT_BASE_DIR = "./documents"

    @PackageScope final DocumentRepository documentRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final TransactionRepository transactionRepository

    DocumentService(DocumentRepository documentRepository, PartyRepository partyRepository, TransactionRepository transactionRepository) {
        this.documentRepository = documentRepository
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
    }

    /**
     * Upload document with transaction boundary safety.
     * 1. Validates file constraints and path traversal
     * 2. Saves Document to DB with flush (forces immediate commit)
     * 3. Writes file to disk
     * 4. Rolls back DB if file write fails (prevents orphaned records)
     *
     * Uses saveAndFlush() to ensure DB record created before file write,
     * so rollback on exception is guaranteed.
     */
    /** Back-compat: default kind = SUPPORTING, no category. */
    Document uploadDocument(MultipartFile file, Long partyId, Long transactionId, String notes) {
        return uploadDocument(file, partyId, transactionId, notes, DocumentKind.SUPPORTING, null)
    }

    Document uploadDocument(MultipartFile file,
                            Long partyId,
                            Long transactionId,
                            String notes,
                            DocumentKind kind,
                            String category) {
        validateFile(file)

        def party = partyId ? partyRepository.findById(partyId).orElse(null) : null
        def transaction = transactionId ? transactionRepository.findById(transactionId).orElse(null) : null

        if (!party && !transaction) {
            throw new ValidationException("Either partyId or transactionId must be provided")
        }

        if (kind == DocumentKind.PRIMARY_BILL) {
            if (!transaction) {
                throw new ValidationException("Primary bill must be attached to a transaction")
            }
            // Enforce max 1 primary bill per transaction: replace existing one (file + row).
            // ponytail: app-level lookup+replace under @Transactional; move to a partial unique
            // index (Postgres) if we migrate off H2 and want DB-level guarantee.
            def existing = documentRepository.findByTransactionIdAndKind(transactionId, DocumentKind.PRIMARY_BILL)
            existing.each { old ->
                try { Files.deleteIfExists(checkedPath(old.storagePath)) } catch (Exception ignored) { /* best effort */ }
                documentRepository.deleteById(old.id)
            }
            if (existing) documentRepository.flush()
        }
        // Supporting docs never carry a category of null-sentinel; blank → null
        String cat = (kind == DocumentKind.PRIMARY_BILL) ? null : (category?.trim() ?: null)

        // Sanitize filename to prevent path traversal: allow only alphanumeric, dash, underscore, dot
        String safeFileName = sanitizeFileName(file.originalFilename)
        String subDir = party ? "parties/${partyId}" : "transactions/${transactionId}"
        String storageDir = "${DOCUMENT_BASE_DIR}/${subDir}"

        File dir = new File(storageDir)
        if (!dir.exists()) dir.mkdirs()

        // Use timestamp + UUID to avoid collisions (prevents overwrite on concurrent uploads)
        String timestamp = System.currentTimeMillis()
        String uuid = UUID.randomUUID().toString().substring(0, 8)  // 8-char unique ID
        String prefix = (kind == DocumentKind.PRIMARY_BILL) ? "bill-" : ""
        String filename = "${prefix}${timestamp}-${uuid}-${safeFileName}"
        String storagePath = "${storageDir}/${filename}"

        // Validate path stays within DOCUMENT_BASE_DIR (prevent directory traversal)
        validateStoragePath(storagePath)

        // Save Document to DB with flush (forces immediate DB commit)
        Document doc = new Document(
            fileName: safeFileName,
            mimeType: file.contentType ?: "application/octet-stream",
            fileSize: file.size,
            storagePath: storagePath,
            uploadedAt: new Date(),
            party: party,
            transaction: transaction,
            notes: notes,
            kind: kind ?: DocumentKind.SUPPORTING,
            category: cat
        )

        try {
            documentRepository.saveAndFlush(doc)  // Force flush to DB immediately
        } catch (Exception e) {
            log.error("Failed to save document to DB: {}", e.message)
            throw new ValidationException("Failed to save document: ${e.message}")
        }

        // Now write file to disk (DB record already committed)
        try {
            Files.write(Paths.get(storagePath), file.bytes)
        } catch (Exception e) {
            log.error("Failed to write file to disk after DB save: {}", e.message)
            // Rollback: delete DB record to prevent orphan
            try {
                documentRepository.deleteById(doc.id)
            } catch (Exception rollbackErr) {
                log.error("Failed to rollback document after file write error: {}", rollbackErr.message)
                // Re-throw rollback error so caller knows both file write AND rollback failed
                throw new ValidationException("File write failed AND rollback failed: ${rollbackErr.message}", rollbackErr)
            }
            throw new ValidationException("Failed to save file: ${e.message}")
        }

        log.info("Document uploaded ({}): {} ({} bytes) for {}", kind, safeFileName, file.size,
                 party ? "Party ${partyId}" : "Transaction ${transactionId}")
        return doc
    }

    /** Overload accepting raw bytes (used by BillImportService — bill PDF is already in memory). */
    Document uploadBillBytes(byte[] bytes,
                             String originalFilename,
                             String contentType,
                             Long transactionId,
                             String notes) {
        if (bytes == null || bytes.length == 0) throw new ValidationException("Empty bill PDF")
        if (bytes.length > MAX_FILE_SIZE) throw new ValidationException("Bill exceeds 5MB limit")

        def transaction = transactionRepository.findById(transactionId).orElse(null)
        if (!transaction) throw new ValidationException("Transaction ${transactionId} not found")

        // Replace any existing primary bill
        def existing = documentRepository.findByTransactionIdAndKind(transactionId, DocumentKind.PRIMARY_BILL)
        existing.each { old ->
            try { Files.deleteIfExists(checkedPath(old.storagePath)) } catch (Exception ignored) { /* best effort */ }
            documentRepository.deleteById(old.id)
        }
        if (existing) documentRepository.flush()

        String safeFileName = sanitizeFileName(originalFilename ?: "bill.pdf")
        String storageDir = "${DOCUMENT_BASE_DIR}/transactions/${transactionId}"
        File dir = new File(storageDir)
        if (!dir.exists()) dir.mkdirs()
        String timestamp = System.currentTimeMillis()
        String uuid = UUID.randomUUID().toString().substring(0, 8)
        String storagePath = "${storageDir}/bill-${timestamp}-${uuid}-${safeFileName}"
        validateStoragePath(storagePath)

        Document doc = new Document(
            fileName: safeFileName,
            mimeType: contentType ?: "application/pdf",
            fileSize: (long) bytes.length,
            storagePath: storagePath,
            uploadedAt: new Date(),
            transaction: transaction,
            notes: notes,
            kind: DocumentKind.PRIMARY_BILL,
            category: null
        )
        try {
            documentRepository.saveAndFlush(doc)
        } catch (Exception e) {
            throw new ValidationException("Failed to save bill: ${e.message}")
        }
        try {
            Files.write(Paths.get(storagePath), bytes)
        } catch (Exception e) {
            try { documentRepository.deleteById(doc.id) } catch (Exception ignored) { /* best effort */ }
            throw new ValidationException("Failed to write bill file: ${e.message}")
        }
        log.info("Primary bill persisted: {} ({} bytes) for txn {}", safeFileName, bytes.length, transactionId)
        return doc
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    Document findById(Long id) {
        return documentRepository.findById(id).orElse(null)
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    Document getPrimaryBill(Long transactionId) {
        def hits = documentRepository.findByTransactionIdAndKind(transactionId, DocumentKind.PRIMARY_BILL)
        return hits ? hits[0] : null
    }

    /** What "View invoice" opens: the bill attached to this row, else the one on another row of the same imported bill. */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    Document getBillToShow(Long transactionId) {
        return getPrimaryBill(transactionId) ?: documentRepository.findBillsOfSameNumber(transactionId).find()
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    List<Document> getSupportingDocs(Long transactionId) {
        return documentRepository.findByTransactionId(transactionId)
            .findAll { it.kind != DocumentKind.PRIMARY_BILL }
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    Set<Long> findTxnIdsWithPrimaryBill(Collection<Long> ids) {
        if (!ids) return Collections.emptySet()
        return (documentRepository.findTxnIdsWithPrimaryBill(ids as List) + documentRepository.findTxnIdsSharingABill()) as Set
    }

    byte[] downloadDocument(Long documentId) {
        def doc = documentRepository.findById(documentId)
            .orElseThrow { new InvalidTransactionException("Document not found: $documentId") }

        try {
            return Files.readAllBytes(checkedPath(doc.storagePath))
        } catch (Exception e) {
            log.error("Failed to read document {}: {}", documentId, e.message)
            throw new ValidationException("Failed to download document: ${e.message}")
        }
    }

    @Transactional
    void deleteDocument(Long documentId) {
        def doc = documentRepository.findById(documentId)
            .orElseThrow { new InvalidTransactionException("Document not found: $documentId") }

        // Delete file first, then DB record
        try {
            Files.deleteIfExists(checkedPath(doc.storagePath))
        } catch (Exception e) {
            log.warn("Failed to delete file for document {}: {}", documentId, e.message)
            // Continue to delete DB record even if file deletion fails
        }

        try {
            documentRepository.deleteById(documentId)
            log.info("Document deleted: {}", doc.fileName)
        } catch (Exception e) {
            log.error("Failed to delete document from DB {}: {}", documentId, e.message)
            throw new ValidationException("Failed to delete document: ${e.message}")
        }
    }

    List<Document> getDocumentsForParty(Long partyId) {
        return documentRepository.findByPartyId(partyId)
    }

    List<Document> getDocumentsForTransaction(Long transactionId) {
        return documentRepository.findByTransactionId(transactionId)
    }

    private void validateFile(MultipartFile file) {
        if (file.isEmpty()) {
            throw new ValidationException("File is empty")
        }
        if (file.size > MAX_FILE_SIZE) {
            throw new ValidationException("File size exceeds 5MB limit")
        }
        if (!ALLOWED_TYPES.contains(file.contentType)) {
            throw new ValidationException("File type not allowed. Allowed: PDF, JPG, PNG, DOC, DOCX, XLS, XLSX")
        }
    }

    static String sanitizeFileName(String fileName) {
        if (!fileName) return "document"
        // Replace any non-alphanumeric chars (except dash, underscore, dot) with underscore
        return fileName.replaceAll(/[^a-zA-Z0-9._-]/, "_")
    }

    // A stored path can come from a restored backup, so it is checked at each use.
    private static java.nio.file.Path checkedPath(String storagePath) {
        validateStoragePath(storagePath)
        return Paths.get(storagePath)
    }

    /**
     * Validate that the storage path is within DOCUMENT_BASE_DIR.
     * Prevents directory traversal attacks (e.g., ../../etc/passwd).
     * Uses canonical paths to resolve symlinks and relative paths.
     */
    static void validateStoragePath(String storagePath) {
        try {
            File baseFile = new File(DOCUMENT_BASE_DIR).canonicalFile
            File requestedFile = new File(storagePath).canonicalFile
            String basePath = baseFile.absolutePath
            String requestedPath = requestedFile.absolutePath

            // Ensure requested path is within or at base directory
            if (!requestedPath.startsWith(basePath + File.separator) && !requestedPath.equals(basePath)) {
                throw new ValidationException("Path traversal detected: requested path is outside document directory")
            }
        } catch (IOException e) {
            throw new ValidationException("Failed to validate path: ${e.message}")
        }
    }
}
