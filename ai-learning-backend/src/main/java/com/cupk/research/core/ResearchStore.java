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

    private boolean fileH2;

    /** File-backed H2 normally buffers committed writes. A process crash must
     * not discard a reservation after the corresponding HTTP request is sent. */
    public void flushExternalReservation() {
        if(fileH2)db.execute("CHECKPOINT SYNC");
    }

    public ResearchStore(JdbcTemplate db, ObjectMapper json, @Value("${research.storage:./data/research/files}") String storage) {
        this.db = db;
        this.json = json;
        this.storage = Path.of(storage).toAbsolutePath().normalize();
    }

    @PostConstruct public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS research_project(id VARCHAR(36) PRIMARY KEY, owner_id INTEGER NOT NULL, title VARCHAR(400) NOT NULL, created_at VARCHAR(40) NOT NULL)");
        db.execute("CREATE TABLE IF NOT EXISTS research_project_visit(project_id VARCHAR(36) PRIMARY KEY, visited_at VARCHAR(40) NOT NULL, sample_json LONGTEXT)");
        db.execute("CREATE TABLE IF NOT EXISTS research_record(id VARCHAR(36) PRIMARY KEY, project_id VARCHAR(36) NOT NULL, kind VARCHAR(40) NOT NULL, revision INTEGER NOT NULL, data_json LONGTEXT NOT NULL, summary_json LONGTEXT, created_at VARCHAR(40) NOT NULL, updated_at VARCHAR(40) NOT NULL)");
        try (var connection = db.getDataSource().getConnection()) {
            var metadata = connection.getMetaData();
            String table = metadata.storesUpperCaseIdentifiers() ? "RESEARCH_RECORD" : "research_record";
            if ("H2".equals(metadata.getDatabaseProductName())) {
                fileH2=!metadata.getURL().startsWith("jdbc:h2:mem:");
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
        lockOwner(ownerId);
        // Compare normalized titles in Java regardless of the database's case/accent collation.
        if(!confirmDuplicate && db.queryForList("SELECT title FROM research_project WHERE owner_id=?",
                String.class,ownerId).stream().map(ResearchStore::projectTitle).anyMatch(title::equals))
            throw new VerificationProblem(409,"DUPLICATE_PROJECT","已有同名项目，请确认是否仍要创建。");
        return insertProject(ownerId,title);
    }

    private Map<String,Object> insertProject(int ownerId,String title) {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO research_project(id,owner_id,title,created_at) VALUES(?,?,?,?)", id, ownerId, title, Instant.now().toString());
        var created = requireProject(id, ownerId);
        created.put("paperCount", 0);
        return created;
    }

    void lockOwner(int ownerId) {
        if (db.queryForList("SELECT id FROM research_user WHERE id=? FOR UPDATE",Integer.class,ownerId).isEmpty())
            throw new ResponseStatusException(NOT_FOUND);
    }

    // Serialize confirmation and idempotency receipts for a single project inside the calling transaction.
    void lockProject(String project, int owner) {
        if (db.queryForList("SELECT id FROM research_project WHERE id=? AND owner_id=? FOR UPDATE",
                String.class, project, owner).isEmpty())
            throw new ResponseStatusException(NOT_FOUND, "该内容不可用");
    }

    private static final String PROJECTS = """
            SELECT p.id,p.owner_id,p.title,p.created_at,v.visited_at,v.sample_json
            FROM research_project p LEFT JOIN research_project_visit v ON p.id=v.project_id
            WHERE p.owner_id=?
            """;

    public List<Map<String,Object>> projects(int ownerId) {
        var rows = db.query(PROJECTS, this::project, ownerId);
        if (rows.isEmpty()) return rows;
        var counts = new HashMap<String,Integer>();
        db.query("""
                SELECT r.project_id, COALESCE(r.summary_json,r.data_json) AS summary
                FROM research_record r JOIN research_project p ON p.id=r.project_id
                WHERE p.owner_id=? AND r.kind='paper'
                """, rs -> {
            if (!Boolean.TRUE.equals(decode(rs.getString("summary")).get("archived")))
                counts.merge(rs.getString("project_id"),1,Integer::sum);
        },ownerId);
        rows.forEach(row -> row.put("paperCount", counts.getOrDefault(row.get("id"),0)));
        // Instant.toString has a variable fractional precision. Lexical ordering can invert visits.
        rows.sort(Comparator.<Map<String,Object>,Instant>comparing(
                row -> Instant.parse(row.get("lastVisitedAt").toString())).reversed()
                .thenComparing(row -> row.get("id").toString()));
        return rows;
    }

    public Map<String,Object> requireProject(String projectId, int ownerId) {
        var rows = db.query(PROJECTS + " AND p.id=?", this::project, ownerId, projectId);
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND, "项目不存在或无权访问");
        return rows.getFirst();
    }

    private Map<String,Object> project(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        String created = rs.getString("created_at");
        String sample = rs.getString("sample_json");
        Map<String,Object> seed = sample == null ? Map.of() : decode(sample);
        var project = new LinkedHashMap<String,Object>();
        project.put("id", rs.getString("id"));
        project.put("ownerId", rs.getInt("owner_id"));
        project.put("title", rs.getString("title"));
        project.put("createdAt", created);
        project.put("lastVisitedAt", Objects.requireNonNullElse(rs.getString("visited_at"),created));
        project.put("sample", sample != null);
        project.put("samplePaperIds", seed.getOrDefault("paperIds",List.of()));
        project.put("sampleArtifactIds", seed.getOrDefault("artifactIds",List.of()));
        return project;
    }

    // Only an explicit open moves a project. Polling, authorization and background jobs are reads.
    @Transactional
    public Map<String,Object> visitProject(String projectId,int ownerId) {
        lockOwner(ownerId);
        lockProject(projectId,ownerId);
        // A coarse system clock may return the same Instant for a create and a visit.
        // Serialize opens per owner and keep them ordered even when the clock repeats.
        Instant visit=Instant.now();
        for(String stamp:db.queryForList("""
                SELECT COALESCE(v.visited_at,p.created_at)
                FROM research_project p LEFT JOIN research_project_visit v ON p.id=v.project_id
                WHERE p.owner_id=?
                """,String.class,ownerId)){
            Instant previous=Instant.parse(stamp);
            if(!visit.isAfter(previous))visit=previous.plusNanos(1);
        }
        String now = visit.toString();
        if (db.update("UPDATE research_project_visit SET visited_at=? WHERE project_id=?",now,projectId)==0)
            db.update("INSERT INTO research_project_visit(project_id,visited_at) VALUES(?,?)",projectId,now);
        var project = requireProject(projectId,ownerId);
        int count = Math.toIntExact(listPaperSummaries(projectId).stream()
                .filter(p -> !Boolean.TRUE.equals(p.get("archived"))).count());
        project.put("paperCount",count);
        return project;
    }

    Optional<String> sampleProject(int ownerId) {
        return db.queryForList("""
                SELECT p.id FROM research_project p JOIN research_project_visit v ON p.id=v.project_id
                WHERE p.owner_id=? AND v.sample_json IS NOT NULL
                """,String.class,ownerId).stream().findFirst();
    }

    void registerSample(String projectId,List<String> paperIds,String artifactId) {
        db.update("INSERT INTO research_project_visit(project_id,visited_at,sample_json) VALUES(?,?,?)",
                projectId,Instant.now().toString(),encode(Map.of("paperIds",paperIds,"artifactIds",List.of(artifactId))));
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

    /** Publish only against the revision we parsed. Cancellation rolls back the complete page swap. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> publishParse(String project, String id, Map<String,Object> paper,
                                           String snapshotId, Map<String,Map<String,Object>> replacementPages) {
        var current=lockPaper(project,id);
        requireRunning();
        if(!Objects.equals(current.get("revision"),paper.get("revision")))
            throw new ResponseStatusException(CONFLICT,"论文已更新，请刷新后重试");
        if(snapshotId!=null) {
            current.put("paperId",id);
            current.putIfAbsent("parserVersion","legacy-word-fragments-v1");
            put(project,"paper_revision",snapshotId,current);
            replacementPages.forEach((pageId,page)->put(project,"page",pageId,page));
        }
        var result=put(project,"paper",id,paper);
        requireRunning();
        return result;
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
        // A lease owner must not replace a cancellation or a newer attempt read by another worker.
        if ("task".equals(kind) && old != null && TaskEvents.managed(old)
                && !Objects.equals(data.get("revision"),old.get("revision")))
            throw new ResponseStatusException(CONFLICT,"任务已更新，请重新读取");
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
        if ("artifact".equals(kind) && old != null) {
            if (Boolean.TRUE.equals(old.get("readOnly")))
                throw new ResponseStatusException(CONFLICT,"此历史成果仅供回看，请新建成果");
            ArtifactHistory.capture(this,projectId,old);
        }
        if (old == null) db.update("INSERT INTO research_record(id,project_id,kind,revision,data_json,summary_json,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)", recordId, projectId, kind, revision, encoded, summary, now, now);
        else if (db.update("UPDATE research_record SET revision=?,data_json=?,summary_json=?,updated_at=? WHERE id=? AND project_id=? AND kind=? AND revision=?", revision, encoded, summary, now, recordId, projectId, kind, revision - 1) != 1)
            throw new ResponseStatusException(CONFLICT, "内容已更新，请刷新后重试");
        return record;
    }

    public synchronized Map<String,Object> editArtifact(String projectId, String id, int revision, String content) {
        var record = get(projectId, "artifact", id);
        if (((Number) record.get("revision")).intValue() != revision) throw new ResponseStatusException(CONFLICT, "草稿已有新版本，请先保留本地修改并刷新");
        if ("chart".equals(record.get("type")) && Boolean.TRUE.equals(record.get("adoptable")))
            throw new ResponseStatusException(CONFLICT,"已核验图注与图形版本绑定，请重新制图");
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
            var cached = summary == null ? null : decode(summary);
            if (cached == null || ("PARTIAL".equals(cached.get("status")) && !cached.containsKey("missingPages"))) {
                cached = paperSummary(get(projectId, "paper", row.get("id").toString()));
                db.update("UPDATE research_record SET summary_json=? WHERE id=? AND revision=?", encode(cached), row.get("id"), row.get("revision"));
            }
            result.add(cached);
        }
        return result;
    }

    private Map<String,Object> paperSummary(Map<String,Object> paper) {
        var result = new LinkedHashMap<String,Object>();
        for (String field : List.of("id", "projectId", "revision", "title", "filename", "fileRef", "sha256", "status", "sourceVersion", "workId", "workRev", "documentVersion", "parseRevision", "parserVersion", "indexVersion", "pageCount", "failedPages", "chunkCount", "actualMode", "duplicateCandidates", "duplicateDecision", "preferred", "archived", "metadata", "warnings", "createdAt", "updatedAt"))
            if (paper.containsKey(field)) result.put(field, paper.get(field));
        if ("PARTIAL".equals(paper.get("status"))) {
            var missing = new TreeSet<Integer>();
            if (paper.get("pages") instanceof List<?> pages)
                for (var value : pages)
                    if (value instanceof Map<?,?> page && page.get("page") instanceof Number n && n.intValue() > 0
                            && ("FAILED".equals(page.get("status")) || page.get("error") != null))
                        missing.add(n.intValue());
            result.put("missingPages", List.copyOf(missing));
        }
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
