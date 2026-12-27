package com.cupk.research;

import com.cupk.research.core.ProjectSample;
import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.ResearchStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/research/projects")
public class ProjectController {
    private final ResearchAuth auth;
    private final ResearchStore store;
    private final ProjectSample samples;

    public ProjectController(ResearchAuth auth,ResearchStore store,ProjectSample samples) {
        this.auth = auth;
        this.store = store;
        this.samples = samples;
    }

    @PostMapping("/{project}/visit")
    public Map<String,Object> visit(HttpServletRequest request,@PathVariable String project) {
        return store.visitProject(project,auth.require(request));
    }

    @PostMapping("/sample")
    public Map<String,Object> sample(HttpServletRequest request) {
        return samples.open(auth.require(request));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> unavailable(Exception ignored) {
        return ResponseEntity.internalServerError().body(Map.of(
                "message","项目暂时无法打开，请稍后重试","code","PROJECT_UNAVAILABLE",
                "requestId",UUID.randomUUID().toString()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,Object>> error(ResponseStatusException error) {
        int status = error.getStatusCode().value();
        String code = switch (status) {
            case 401 -> "AUTH_REQUIRED";
            case 404 -> "NOT_FOUND";
            default -> "REQUEST_FAILED";
        };
        return ResponseEntity.status(status).body(Map.of("code",code,"requestId",UUID.randomUUID().toString(),
                "message",status == 401 ? "请先登录" : status == 404 ? "该内容不可用" : "无法打开此项目"));
    }
}
