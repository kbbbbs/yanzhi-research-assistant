package com.cupk.research;

import com.cupk.research.core.IdeaDiscovery;
import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.VerificationProblem;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/research/projects/{project}/ideas")
public class IdeaController {
    private final ResearchAuth auth;
    private final IdeaDiscovery discovery;

    public IdeaController(ResearchAuth auth,IdeaDiscovery discovery) {
        this.auth=auth;
        this.discovery=discovery;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> discover(HttpServletRequest request,@PathVariable String project,
                                       @RequestBody Map<String,Object> input) {
        return discovery.discover(auth.require(request),project,input);
    }

    @GetMapping
    public List<Map<String,Object>> list(HttpServletRequest request,@PathVariable String project) {
        return discovery.list(auth.require(request),project);
    }

    @GetMapping("/{id}")
    public Map<String,Object> read(HttpServletRequest request,@PathVariable String project,@PathVariable String id) {
        return discovery.read(auth.require(request),project,id);
    }

    @PostMapping("/{id}/edit")
    public Map<String,Object> edit(HttpServletRequest request,@PathVariable String project,@PathVariable String id,
                                   @RequestBody Map<String,Object> input) {
        return discovery.edit(auth.require(request),project,id,input);
    }

    @ExceptionHandler(VerificationProblem.class)
    public ResponseEntity<Map<String,Object>> invalid(VerificationProblem error) {
        return ResponseEntity.status(error.status()).body(Map.of("code",error.code(),"message",error.getMessage()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,Object>> unavailable(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message",Objects.toString(error.getReason(),"该内容不可用")));
    }
}
