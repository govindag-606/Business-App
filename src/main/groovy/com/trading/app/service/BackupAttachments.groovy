package com.trading.app.service

import com.trading.app.exception.ValidationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.sql.Connection
import java.sql.Statement

/** The attached bill and document files of a backup, one folder per document: attachments/&lt;document id&gt;/&lt;file name&gt;. */
class BackupAttachments {

    private static final Logger log = LoggerFactory.getLogger(BackupAttachments.class)

    /**
     * Copies the files of one firm, or of every firm when firmId is null, into the backup folder.
     * @param leftOut gets the documents whose file could not be read; null = such a file stops the backup
     */
    static void copyInto(File tmpDir, Long firmId, Statement s, List<Long> leftOut) {
        documentPaths(s, firmId).each { Long docId, String path ->
            File src = existingFile(path)
            if (src == null) {
                log.warn("The file of document {} is missing or outside the documents folder; skipping", docId)
                return
            }
            File dstDir = new File(tmpDir, "attachments/${docId}")
            dstDir.mkdirs()
            File dst = new File(dstDir, src.name)
            try {
                Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (IOException e) {
                if (tmpDir.usableSpace < src.length()) throw new IllegalStateException("No space for the backup in ${tmpDir.parent}. Free some disk space and try again.", e)
                if (leftOut == null) throw new ValidationException("The attached file ${src.name} could not be read, so no backup was made. Close the program that uses it and try again.", e)
                log.error("The file of document {} could not be read: {}", docId, e.class.simpleName)
                dst.delete()
                leftOut << docId
            }
        }
    }

    /**
     * Call after the rows are saved: puts each file under documents/restored/&lt;new id&gt;/ and points its row there.
     * @param docIds old document id → new one; null when the rows kept their ids (full restore)
     * @return how many documents have no file now
     */
    static int restore(File tmpDir, Long firmId, Map<Long, Long> docIds, Connection conn) {
        File[] dirs = new File(tmpDir, "attachments").listFiles({ File f -> f.isDirectory() && f.name.isLong() } as FileFilter)
        Map<Long, String> paths = conn.createStatement().withCloseable { documentPaths(it, firmId) }
        // A file that belongs to another firm's document is not this firm's, even when the backup names it.
        Set<Object> taken = firmId == null ? [] as Set : conn.createStatement().withCloseable { s ->
            documentPaths(s, null).findAll { !paths.containsKey(it.key) }.values().collect { fullPath(it) } as Set }
        conn.prepareStatement("UPDATE \"PUBLIC\".\"DOCUMENT\" SET STORAGE_PATH = ? WHERE ID = ?").withCloseable { ps ->
            Closure point = { Long id, String path ->
                ps.setString(1, path)
                ps.setLong(2, id)
                ps.executeUpdate()
                paths[id] = path
            }
            dirs.each { File dir ->
                Long oldId = dir.name as Long, id = docIds == null ? oldId : docIds[oldId]
                File src = dir.listFiles({ File f -> f.isFile() } as FileFilter)?.find()
                if (src == null || !paths.containsKey(id)) return
                try {
                    String path = "${DocumentService.DOCUMENT_BASE_DIR}/restored/${id}/${src.name}"
                    DocumentService.validateStoragePath(path)
                    File dst = new File(path)
                    dst.parentFile.mkdirs()
                    Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    point(id, path)
                } catch (Exception e) {
                    log.warn("The file of document {} could not be restored: {}", id, e.message)
                }
            }
            paths.findAll { !isSafe(it.value) || (it.value && fullPath(it.value) in taken) }.keySet().toList().each { Long id -> point(id, missingPath(paths[id])) }
        }
        return paths.values().count { existingFile(it) == null }
    }

    /** How many documents have no file on the disk, so that no backup can hold it. */
    static int missing(Long firmId, Statement s) { documentPaths(s, firmId).values().count { existingFile(it) == null } as int }

    /** A path from a backup as it may be stored: one outside the documents folder only keeps its file name. */
    static String safePath(String path) {
        return !path || isSafe(path) ? path : missingPath(path)
    }

    private static String missingPath(String path) {
        if (!path) return path
        return "${DocumentService.DOCUMENT_BASE_DIR}/restored/missing/${DocumentService.sanitizeFileName(path.tokenize('/\\').last()).takeRight(200)}"
    }

    private static boolean isSafe(String path) {
        try { DocumentService.validateStoragePath(path); return true } catch (Exception ignored) { return false }
    }

    private static Object fullPath(String path) {
        try { return path ? new File(path).canonicalPath : null } catch (IOException ignored) { return path }
    }

    private static File existingFile(String path) {
        File f = path && isSafe(path) ? new File(path) : null
        return f?.isFile() ? f : null
    }

    private static Map<Long, String> documentPaths(Statement s, Long firmId) {
        Map<Long, String> paths = [:]
        String where = firmId == null ? "" : " WHERE FIRM_ID = ${firmId.longValue()}"
        s.executeQuery("SELECT ID, STORAGE_PATH FROM \"PUBLIC\".\"DOCUMENT\"" + where).withCloseable { rs ->
            while (rs.next()) paths[rs.getLong(1)] = rs.getString(2)
        }
        return paths
    }
}
