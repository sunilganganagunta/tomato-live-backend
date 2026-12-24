package com.tomatolive.eval;

import com.tomatolive.eval.EvalActorsDtos.EvalActorsRequest;
import com.tomatolive.eval.EvalActorsDtos.EvalActorsResponse;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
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
    public ResponseEntity<EvalActorsResponse> createActors(
            @Parameter(
                    name = "X-Eval-Secret",
                    in = ParameterIn.HEADER,
                    required = true,
                    description = "Required when evaluator actor provisioning is enabled; provisioning is disabled otherwise.")
            @RequestHeader(value = "X-Eval-Secret", required = false) String evalSecret,
            @Valid @RequestBody EvalActorsRequest request) {
        evalActorsService.requireProvisioningAccess(evalSecret);
        return ResponseEntity.status(HttpStatus.CREATED).body(evalActorsService.generateActors(request));
    }
}
