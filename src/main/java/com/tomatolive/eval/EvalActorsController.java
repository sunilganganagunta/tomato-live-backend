package com.tomatolive.eval;

import com.tomatolive.eval.EvalActorsDtos.EvalActorsRequest;
import com.tomatolive.eval.EvalActorsDtos.EvalActorsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/eval")
@Tag(name = "Evaluation Hooks", description = "Hackathon actor provisioning hook (guarded by EVAL_ACTORS_ENABLED)")
public class EvalActorsController {

    private final EvalActorsService evalActorsService;

    public EvalActorsController(EvalActorsService evalActorsService) {
        this.evalActorsService = evalActorsService;
    }

    @PostMapping("/actors")
    @Operation(summary = "Provision test riders, restaurants, and customers with valid JWTs")
    public ResponseEntity<EvalActorsResponse> createActors(@Valid @RequestBody EvalActorsRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(evalActorsService.generateActors(request));
    }
}
