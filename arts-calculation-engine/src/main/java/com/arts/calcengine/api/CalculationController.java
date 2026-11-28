package com.arts.calcengine.api;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.engine.CalculationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transactions")
public class CalculationController {
    private final CalculationService service;

    public CalculationController(CalculationService service) {
        this.service = service;
    }

    @PostMapping("/calculate")
    public RetailTransactionResponse calculate(@RequestBody CalculationRequest request) {
        return service.calculate(request);
    }
}
