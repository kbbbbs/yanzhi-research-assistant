package com.cupk.research.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.CancellationException;

import static org.springframework.http.HttpStatus.*;

/** Versioned project records. Every HTTP caller authorizes the project before accessing a child. */
@Repository
public class ResearchStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Path storage;
    private final ThreadLocal<BooleanSupplier> cancellation = new ThreadLocal<>();

    public void beginWork(BooleanSupplier cancelled) { cancellation.set(cancelled); }
    public void endWork() { cancellation.remove(); }
    private void requireRunning() {
        var check = cancellation.get();
        if (check != null && check.getAsBoolean()) throw new CancellationException();
    }

    public ResearchStore(JdbcTemplate db, ObjectMapper json, @Value("${research.storage:./data/research/files}") String storage) {
        this.db = db;
        this.json = json;
        this.storage = Path.of(storage).toAbsolutePath().normalize();
    }

    @PostConstruct public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS research_project(id VARCHAR(36) PRIMARY KEY, owner_id INTEGER NOT NULL, title VARCHAR(400) NOT NULL, created_at VARCHAR(40) NOT NULL)");
        db.execute("CREATE TABLE IF NOT EXISTS research_record(id VARCHAR(36) PRIMARY KEY, project_id VARCHAR(36) NOT NULL, kind VARCHAR(40) NOT NULL, revision INTEGER NOT NULL, data_json LONGTEXT NOT NULL, summary_json LONGTEXT, created_at VARCHAR(40) NOT NULL, updated_at VARCHAR(40) NOT NULL)");
        try (var connection = db.getDataSource().getConnection()) {
            var metadata = connection.getMetaData();
            String table = metadata.storesUpperCaseIdentifiers() ? "RESEARCH_RECORD" : "research_record";
            if ("H2".equals(metadata.getDatabaseProductName())) {
                String projects = metadata.storesUpperCaseIdentifiers() ? "RESEARCH_PROJECT" : "research_project";
                boolean widen = false;
                try (var columns = metadata.getColumns(null, null, projects, null)) {
                    while (columns.next()) {
                        if (projects.equalsIgnoreCase(columns.getString("TABLE_NAME"))
                                && "title".equalsIgnoreCase(columns.getString("COLUMN_NAME"))
                                && columns.getInt("COLUMN_SIZE") < 400) widen = true;
                    }
                }
                if (widen) db.execute("ALTER TABLE research_project ALTER COLUMN title VARCHAR(400) NOT NULL");
            }
            boolean exists = false;
            try (var columns = metadata.getColumns(null, null, table, null)) {
                while (columns.next()) if ("summary_json".equalsIgnoreCase(columns.getString("COLUMN_NAME"))) exists = true;
            }
            if (!exists) db.execute("ALTER TABLE research_record ADD COLUMN summary_json LONGTEXT");
        } catch (java.sql.SQLException failure) { throw new IllegalStateException("Cannot migrate research summaries", failure); }
        try { Files.createDirectories(storage); }
        catch (Exception failure) { throw new IllegalStateException("Cannot initialize research storage", failure); }
    }

    private static String projectTitle(String title) {
        return title == null ? "" : title.replaceAll("(?U)^[\\s\\uFEFF]+|[\\s\\uFEFF]+$", "");
    }

    private static String validatedProjectTitle(int ownerId,String raw) {
        String title=projectTitle(raw);
        if (ownerId < 1 || title.isEmpty() || title.codePointCount(0,title.length()) > 200)
            throw new ResponseStatusException(BAD_REQUEST, "项目名称须为 1–200 个字符");
        return title;
    }

    /** Existing trusted imports can still create independent projects with identical titles. */
    public Map<String,Object> createProject(int ownerId,String title) {
        return insertProject(ownerId,validatedProjectTitle(ownerId,title));
    }

    /** Serialize browser creates on this account, including the first project.
     * A second tab must observe the committed title before it may insert a duplicate. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> createProject(int ownerId,String rawTitle,boolean confirmDuplicate) {
        String title=validatedProjectTitle(ownerId,rawTitle);
        if(db.queryForList("SELECT id FROM research_user WHERE id=? FOR UPDATE",Integer.class,ownerId).isEmpty())
            throw new ResponseStatusException(NOT_FOUND);
        // Compare normalized titles in Java regardless of the database's case/accent collation.
        if(!confirmDuplicate && db.queryForList("SELECT title FROM research_project WHERE owner_id=?",
                String.class,ownerId).stream().map(ResearchStore::projectTitle).anyMatch(title::equals))
            throw new VerificationProblem(409,"DUPLICATE_PROJECT","已有同名项目，请确认是否仍要创建。");
        return insertProject(ownerId,title);
    }

    private Map<String,Object> insertProject(int ownerId,String title) {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO research_project(id,owner_id,title,created_at) VALUES(?,?,?,?)", id, ownerId, title, Instant.now().toString());
        return requireProject(id, ownerId);
    }

    // Serialize confirmation and idempotency receipts for a single project inside the calling transaction.
    void lockProject(String project, int owner) {
        if (db.queryForList("SELECT id FROM research_project WHERE id=? AND owner_id=? FOR UPDATE",
                String.class, project, owner).isEmpty())
            throw new ResponseStatusException(NOT_FOUND, "该内容不可用");
    }

    public List<Map<String,Object>> projects(int ownerId) {
        return db.query("SELECT * FROM research_project WHERE owner_id=? ORDER BY created_at DESC", (rs, n) -> project(rs.getString("id"), rs.getInt("owner_id"), rs.getString("title"), rs.getString("created_at")), ownerId);
    }

    public Map<String,Object> requireProject(String projectId, int ownerId) {
        var rows = db.query("SELECT * FROM research_project WHERE id=? AND owner_id=?", (rs,n) -> project(rs.getString("id"), rs.getInt("owner_id"), rs.getString("title"), rs.getString("created_at")), projectId, ownerId);
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND, "项目不存在或无权访问");
        return rows.getFirst();
    }

    private Map<String,Object> project(String id, int owner, String title, String created) {
        return Map.of("id", id, "ownerId", owner, "title", title, "createdAt", created);
    }

    public int projectOwner(String project) {
        return db.queryForObject("SELECT owner_id FROM research_project WHERE id=?", Integer.class, project);
    }

    /** Called inside a project transaction. Hold the paper row until the preview or receipt commits. */
    Map<String,Object> lockPaper(String project, String id) {
        var rows = db.queryForList("SELECT data_json FROM research_record WHERE project_id=? AND kind='paper' AND id=? FOR UPDATE",
                String.class, project, id);
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND, "记录不存在");
        return decode(rows.getFirst());
    }

    public Map<String,Object> put(String projectId, String kind, String id, Map<String,Object> data) {
        // Never wait for a paper row while holding the shared task/record monitor.
        if ("paper".equals(kind)) return write(projectId,kind,id,data);
        synchronized (this) { return write(projectId,kind,id,data); }
    }

    private Map<String,Object> write(String projectId, String kind, String id, Map<String,Object> data) {
        if (!"task".equals(kind)) requireRunning();
        if (kind == null || !kind.matches("[a-z_]{1,40}")) throw new IllegalArgumentException("Invalid record kind");
        String recordId = id == null ? UUID.randomUUID().toString() : id;
        var old = find(projectId, kind, recordId);
        int revision = old == null ? 1 : ((Number) old.get("revision")).intValue() + 1;
        String now = Instant.now().toString();
        var record = new LinkedHashMap<>(data);
        if ("paper".equals(kind) && old != null) {
            // A long-running parse can return after archival or an identity decision.
            if (Boolean.TRUE.equals(old.get("archived"))) record.put("archived",true);
            if (data.get("revision") instanceof Number n && n.intValue() < revision - 1) {
                for (String field : List.of("workId","workRev","duplicateDecision","preferred","matchedVersionId")) {
                    if (old.containsKey(field)) record.put(field,old.get(field));
                    else record.remove(field);
                }
                if (((Number)old.getOrDefault("parseRevision",1)).intValue()
                        > ((Number)data.getOrDefault("parseRevision",1)).intValue())
                    throw new ResponseStatusException(CONFLICT, "解析版本已更新，请刷新后重试");
            }
        }
        record.put("id", recordId); record.put("projectId", projectId); record.put("revision", revision);
        record.put("createdAt", old == null ? now : old.get("createdAt")); record.put("updatedAt", now);
        String encoded = encode(record);
        String summary = "paper".equals(kind) ? encode(paperSummary(record)) : null;
        if (old == null) db.update("INSERT INTO research_record(id,project_id,kind,revision,data_json,summary_json,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)", recordId, projectId, kind, revision, encoded, summary, now, now);
        else if (db.update("UPDATE research_record SET revision=?,data_json=?,summary_json=?,updated_at=? WHERE id=? AND project_id=? AND kind=? AND revision=?", revision, encoded, summary, now, recordId, projectId, kind, revision - 1) != 1)
            throw new ResponseStatusException(CONFLICT, "内容已更新，请刷新后重试");
        return record;
    }

    public synchronized Map<String,Object> editArtifact(String projectId, String id, int revision, String content) {
        var record = get(projectId, "artifact", id);
        if (((Number) record.get("revision")).intValue() != revision) throw new ResponseStatusException(CONFLICT, "草稿已有新版本，请先保留本地修改并刷新");
        record.put("content", content);
        return put(projectId, "artifact", id, record);
    }

    public Map<String,Object> get(String projectId, String kind, String id) {
        var record = find(projectId, kind, id);
        if (record == null) throw new ResponseStatusException(NOT_FOUND, "记录不存在");
        return record;
    }

    Map<String,Object> find(String projectId, String kind, String id) {
        var rows = db.queryForList("SELECT data_json FROM research_record WHERE project_id=? AND kind=? AND id=?", String.class, projectId, kind, id);
        return rows.isEmpty() ? null : decode(rows.getFirst());
    }

    public List<Map<String,Object>> list(String projectId, String kind) {
        return db.queryForList("SELECT data_json FROM research_record WHERE project_id=? AND kind=? ORDER BY created_at", String.class, projectId, kind).stream().map(this::decode).toList();
    }

    public synchronized List<Map<String,Object>> listPaperSummaries(String projectId) {
        var result = new ArrayList<Map<String,Object>>();
        for (var row : db.queryForList("SELECT id,revision,summary_json FROM research_record WHERE project_id=? AND kind='paper' ORDER BY created_at", projectId)) {
            String summary = (String) row.get("summary_json");
            if (summary == null) {
                var paper = get(projectId, "paper", row.get("id").toString());
                summary = encode(paperSummary(paper));
                db.update("UPDATE research_record SET summary_json=? WHERE id=? AND revision=?", summary, row.get("id"), row.get("revision"));
            }
            result.add(decode(summary));
        }
        return result;
    }

    private Map<String,Object> paperSummary(Map<String,Object> paper) {
        var result = new LinkedHashMap<String,Object>();
        for (String field : List.of("id", "projectId", "revision", "title", "filename", "fileRef", "sha256", "status", "sourceVersion", "workId", "workRev", "documentVersion", "parseRevision", "parserVersion", "indexVersion", "pageCount", "failedPages", "chunkCount", "actualMode", "duplicateCandidates", "duplicateDecision", "preferred", "archived", "metadata", "warnings", "createdAt", "updatedAt"))
            if (paper.containsKey(field)) result.put(field, paper.get(field));
        for (String field : List.of("abstract", "abstractText", "authors", "year", "doi", "arxivId", "sourceUrl", "pdfUrl", "githubUrl"))
            if (paper.containsKey(field)) result.put(field, paper.get(field));
        return result;
    }

    public List<Map<String,Object>> all(String kind) {
        return db.queryForList("SELECT data_json FROM research_record WHERE kind=? ORDER BY created_at", String.class, kind).stream().map(this::decode).toList();
    }

    public void delete(String projectId, String kind, String id) {
        get(projectId, kind, id);
        db.update("DELETE FROM research_record WHERE project_id=? AND kind=? AND id=?", projectId, kind, id);
    }

    public Path file(String projectId, String fileRef) {
        if (projectId == null || !projectId.matches("[a-f0-9-]{36}") || fileRef == null || !fileRef.matches("[a-f0-9-]{36}")) throw new ResponseStatusException(BAD_REQUEST, "文件标识无效");
        Path path = storage.resolve(projectId).resolve(fileRef).normalize();
        if (!path.startsWith(storage) || !Files.isRegularFile(path)) throw new ResponseStatusException(NOT_FOUND, "文件不存在");
        return path;
    }

    public String saveFile(String projectId, InputStream input, long maxBytes) {
        requireRunning();
        if (projectId == null || !projectId.matches("[a-f0-9-]{36}")) throw new ResponseStatusException(BAD_REQUEST, "项目标识无效");
        Path path = storage.resolve(projectId).resolve(UUID.randomUUID().toString());
        try {
            Files.createDirectories(path.getParent());
            try (var stream = Files.newOutputStream(path)) {
                byte[] buffer = new byte[65536]; long total = 0; int read;
                while ((read = input.read(buffer)) >= 0) {
                    requireRunning();
                    total += read;
                    if (total > maxBytes) throw new ResponseStatusException(PAYLOAD_TOO_LARGE, "文件超过容量上限");
                    stream.write(buffer, 0, read);
                }
                if (total == 0) throw new ResponseStatusException(BAD_REQUEST, "文件为空");
            }
            return path.getFileName().toString();
        } catch (Exception failure) {
            try { Files.deleteIfExists(path); } catch (Exception ignored) { }
            if (failure instanceof CancellationException cancelled) throw cancelled;
            if (failure instanceof ResponseStatusException response) throw response;
            throw new ResponseStatusException(INTERNAL_SERVER_ERROR, "文件保存失败");
        }
    }

    private String encode(Map<String,Object> value) {
        try { return json.writeValueAsString(value); }
        catch (Exception failure) { throw new IllegalArgumentException("Invalid record", failure); }
    }

    private Map<String,Object> decode(String value) {
        try { return json.readValue(value, new TypeReference<LinkedHashMap<String,Object>>() { }); }
        catch (Exception failure) { throw new IllegalStateException("Stored record cannot be decoded", failure); }
    }
}
