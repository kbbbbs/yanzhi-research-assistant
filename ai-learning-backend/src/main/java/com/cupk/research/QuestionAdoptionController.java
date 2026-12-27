package com.cupk.research;

import com.cupk.research.core.QuestionAdoption;
import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.VerificationProblem;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/research/projects/{project}/questions")
public class QuestionAdoptionController {
    private final ResearchAuth auth;
    private final QuestionAdoption adoption;

    public QuestionAdoptionController(ResearchAuth auth,QuestionAdoption adoption) {
        this.auth=auth;
        this.adoption=adoption;
    }

    @PostMapping("/{task}/preview")
    public Map<String,Object> preview(HttpServletRequest request,@PathVariable String project,
                                      @PathVariable String task,@RequestBody Map<String,Object> input) {
        return adoption.preview(auth.require(request),project,task,input);
    }

    @PostMapping("/{task}/apply")
    public Map<String,Object> apply(HttpServletRequest request,@PathVariable String project,
                                    @PathVariable String task,@RequestBody Map<String,Object> input) {
        return adoption.apply(auth.require(request),project,task,request.getHeader("Idempotency-Key"),input);
    }

    @PostMapping("/{task}/save")
    public Map<String,Object> save(HttpServletRequest request,@PathVariable String project,
                                   @PathVariable String task,@RequestBody Map<String,Object> input) {
        return adoption.save(auth.require(request),project,task,request.getHeader("Idempotency-Key"),input);
    }

    @GetMapping
    public List<Map<String,Object>> list(HttpServletRequest request,@PathVariable String project) {
        return adoption.list(auth.require(request),project);
    }

    @ExceptionHandler(VerificationProblem.class)
    public ResponseEntity<Map<String,Object>> bad(VerificationProblem error) {
        var data=new LinkedHashMap<>(error.details());
        data.put("code",error.code());data.put("message",error.getMessage());
        return ResponseEntity.status(error.status()).body(data);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,String>> unavailable(ResponseStatusException error) {
        boolean login=error.getStatusCode().value()==401;
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("code",login?"UNAUTHORIZED":"NOT_FOUND",
                "message",login?"请先登录":"该内容不可用"));
    }
}
