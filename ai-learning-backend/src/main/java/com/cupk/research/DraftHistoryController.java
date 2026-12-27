package com.cupk.research;

import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.VerificationDrafts;
import com.cupk.research.core.VerificationProblem;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** P13.07. A history record is never an editable resource. */
@RestController
@RequestMapping("/api/research/projects/{project}/drafts")
public class DraftHistoryController {
    private final ResearchAuth auth;
    private final VerificationDrafts drafts;

    public DraftHistoryController(ResearchAuth auth,VerificationDrafts drafts) {
        this.auth=auth;
        this.drafts=drafts;
    }

    @PostMapping("/{id}/copy")
    public ResponseEntity<Map<String,Object>> copy(HttpServletRequest request,
                                                   @PathVariable String project,@PathVariable String id,
                                                   @RequestBody Map<String,Object> input) {
        return ResponseEntity.status(201).body(drafts.copy(auth.require(request),project,id,
                request.getHeader("Idempotency-Key"),input));
    }

    @ExceptionHandler(VerificationProblem.class)
    public ResponseEntity<Map<String,Object>> problem(VerificationProblem error) {
        var data=new LinkedHashMap<>(error.details());
        data.put("code",error.code());
        data.put("message",error.getMessage());
        data.put("requestId",UUID.randomUUID().toString());
        return ResponseEntity.status(error.status()).body(data);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,String>> unavailable(ResponseStatusException error) {
        int status=error.getStatusCode().value();
        String code=switch (status) {
            case 401 -> "AUTH_REQUIRED";
            case 404 -> "NOT_FOUND";
            default -> "REQUEST_FAILED";
        };
        return ResponseEntity.status(status).body(Map.of("code",code,"requestId",UUID.randomUUID().toString(),
                "message",status==401?"登录已过期":"该稿件修订或目标范围不可用"));
    }
}
