package com.trading.app.service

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

    @Autowired DocumentRepository documentRepository
    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository

    Document uploadDocument(MultipartFile file, Long partyId, Long transactionId, String notes) {
        validateFile(file)

        def party = partyId ? partyRepository.findById(partyId).orElse(null) : null
        def transaction = transactionId ? transactionRepository.findById(transactionId).orElse(null) : null

        if (!party && !transaction) {
            throw new RuntimeException("Either partyId or transactionId must be provided")
        }

        String originalFileName = file.originalFilename
        String subDir = party ? "parties/${partyId}" : "transactions/${transactionId}"
        String storageDir = "${DOCUMENT_BASE_DIR}/${subDir}"

        File dir = new File(storageDir)
        if (!dir.exists()) dir.mkdirs()

        // Use timestamp-based filename to avoid collisions
        String timestamp = System.currentTimeMillis()
        String filename = "${timestamp}-${originalFileName}"
        String storagePath = "${storageDir}/${filename}"

        try {
            Files.write(Paths.get(storagePath), file.bytes)
        } catch (Exception e) {
            log.error("Failed to write file to disk: {}", e.message)
            throw new RuntimeException("Failed to save file: ${e.message}")
        }

        Document doc = new Document(
            fileName: originalFileName,
            mimeType: file.contentType ?: "application/octet-stream",
            fileSize: file.size,
            storagePath: storagePath,
            uploadedAt: new Date(),
            party: party,
            transaction: transaction,
            notes: notes
        )

        documentRepository.save(doc)
        log.info("Document uploaded: {} ({} bytes) for {}", originalFileName, file.size,
                 party ? "Party ${partyId}" : "Transaction ${transactionId}")
        return doc
    }

    byte[] downloadDocument(Long documentId) {
        def doc = documentRepository.findById(documentId)
            .orElseThrow { new RuntimeException("Document not found: $documentId") }

        try {
            return Files.readAllBytes(Paths.get(doc.storagePath))
        } catch (Exception e) {
            log.error("Failed to read document {}: {}", documentId, e.message)
            throw new RuntimeException("Failed to download document: ${e.message}")
        }
    }

    @Transactional
    void deleteDocument(Long documentId) {
        def doc = documentRepository.findById(documentId)
            .orElseThrow { new RuntimeException("Document not found: $documentId") }

        try {
            Files.deleteIfExists(Paths.get(doc.storagePath))
            documentRepository.deleteById(documentId)
            log.info("Document deleted: {}", doc.fileName)
        } catch (Exception e) {
            log.error("Failed to delete document {}: {}", documentId, e.message)
            throw new RuntimeException("Failed to delete document: ${e.message}")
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
            throw new RuntimeException("File is empty")
        }
        if (file.size > MAX_FILE_SIZE) {
            throw new RuntimeException("File size exceeds 5MB limit")
        }
        if (!ALLOWED_TYPES.contains(file.contentType)) {
            throw new RuntimeException("File type not allowed. Allowed: PDF, JPG, PNG, DOC, DOCX, XLS, XLSX")
        }
    }
}
