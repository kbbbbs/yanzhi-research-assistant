package com.cupk.research;

import com.cupk.research.core.DraftAssist;
import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.VerificationProblem;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/research/projects/{project}/draft-assist")
public class DraftAssistController {
    private final ResearchAuth auth;
    private final DraftAssist assist;

    public DraftAssistController(ResearchAuth auth, DraftAssist assist) {
        this.auth=auth;
        this.assist=assist;
    }

    @PostMapping
    public Map<String,Object> preview(HttpServletRequest request, @PathVariable String project,
                                      @RequestBody Map<String,Object> input) {
        return assist.preview(auth.require(request),project,input);
    }

    @ExceptionHandler(VerificationProblem.class)
    ResponseEntity<Map<String,Object>> validation(VerificationProblem problem) {
        return failure(problem.status(),problem.code(),problem.getMessage());
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String,Object>> access(ResponseStatusException problem) {
        int status=problem.getStatusCode().value();
        return switch(status) {
            case 401 -> failure(401,"AUTH_REQUIRED","登录已失效，请重新登录。");
            case 404 -> failure(404,"NOT_FOUND","该内容不可用");
            default -> failure(status,"REQUEST_FAILED","草稿预览失败，请刷新后重试。");
        };
    }

    private static ResponseEntity<Map<String,Object>> failure(int status,String code,String message) {
        return ResponseEntity.status(status).body(Map.of(
                "code",code,"message",message,"requestId",UUID.randomUUID().toString()));
    }
}
