package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException

import com.trading.app.entity.Document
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
    private static final String DOCUMENT_BASE_DIR = "./documents"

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
    Document uploadDocument(MultipartFile file, Long partyId, Long transactionId, String notes) {
        validateFile(file)

        def party = partyId ? partyRepository.findById(partyId).orElse(null) : null
        def transaction = transactionId ? transactionRepository.findById(transactionId).orElse(null) : null

        if (!party && !transaction) {
            throw new ValidationException("Either partyId or transactionId must be provided")
        }

        // Sanitize filename to prevent path traversal: allow only alphanumeric, dash, underscore, dot
        String safeFileName = sanitizeFileName(file.originalFilename)
        String subDir = party ? "parties/${partyId}" : "transactions/${transactionId}"
        String storageDir = "${DOCUMENT_BASE_DIR}/${subDir}"

        File dir = new File(storageDir)
        if (!dir.exists()) dir.mkdirs()

        // Use timestamp + UUID to avoid collisions (prevents overwrite on concurrent uploads)
        String timestamp = System.currentTimeMillis()
        String uuid = UUID.randomUUID().toString().substring(0, 8)  // 8-char unique ID
        String filename = "${timestamp}-${uuid}-${safeFileName}"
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
            notes: notes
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

        log.info("Document uploaded: {} ({} bytes) for {}", safeFileName, file.size,
                 party ? "Party ${partyId}" : "Transaction ${transactionId}")
        return doc
    }

    byte[] downloadDocument(Long documentId) {
        def doc = documentRepository.findById(documentId)
            .orElseThrow { new InvalidTransactionException("Document not found: $documentId") }

        try {
            return Files.readAllBytes(Paths.get(doc.storagePath))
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
            Files.deleteIfExists(Paths.get(doc.storagePath))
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

    private String sanitizeFileName(String fileName) {
        if (!fileName) return "document"
        // Replace any non-alphanumeric chars (except dash, underscore, dot) with underscore
        return fileName.replaceAll(/[^a-zA-Z0-9._-]/, "_")
    }

    /**
     * Validate that the storage path is within DOCUMENT_BASE_DIR.
     * Prevents directory traversal attacks (e.g., ../../etc/passwd).
     * Uses canonical paths to resolve symlinks and relative paths.
     */
    private void validateStoragePath(String storagePath) {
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
