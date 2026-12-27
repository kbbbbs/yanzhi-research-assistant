package com.cupk.research;

import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.ResearchRegionReview;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
@RequestMapping("/api/research/projects/{project}/papers/{id}/pages/{page}/review")
public class RegionReviewController {
    private final ResearchAuth auth;
    private final ResearchRegionReview review;
    public RegionReviewController(ResearchAuth auth,ResearchRegionReview review) {
        this.auth=auth;this.review=review;
    }

    @GetMapping
    public ResponseEntity<Map<String,Object>> describe(HttpServletRequest request,@PathVariable String project,
            @PathVariable String id,@PathVariable int page,@RequestParam int parseRevision) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(review.describe(auth.require(request),project,id,page,parseRevision));
    }

    @PostMapping("/preview")
    public Map<String,Object> preview(HttpServletRequest request,@PathVariable String project,@PathVariable String id,
            @PathVariable int page,@RequestBody Map<String,Object> body) {
        return review.preview(auth.require(request),project,id,page,body);
    }

    @PostMapping("/{action:confirm|cancel}")
    public Map<String,Object> finish(HttpServletRequest request,@PathVariable String project,@PathVariable String id,
            @PathVariable int page,@PathVariable String action,@RequestBody Map<String,Object> body) {
        return review.finish(auth.require(request),project,id,page,body,"confirm".equals(action));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,Object>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("message",Objects.toString(error.getMessage(),"选区无效")));
    }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,Object>> conflict(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message",Objects.toString(error.getReason(),"请重新核对原件")));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> failed() {
        return ResponseEntity.internalServerError().body(Map.of("message","解析或索引处理失败，原修订已保留，请重试"));
    }
}
