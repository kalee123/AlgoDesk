package com.app.algodesk.controller;

import com.app.algodesk.service.OptionChainService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping(value = "/api/option-chain", produces = MediaType.APPLICATION_JSON_VALUE)
public class OptionChainController {

    private final OptionChainService optionChainService;

    public OptionChainController(OptionChainService optionChainService) {
        this.optionChainService = optionChainService;
    }

    // GET /api/option-chain/underlyings -> ["BANKNIFTY", "NIFTY", "RELIANCE", ...]
    @GetMapping("/underlyings")
    public String underlyings() {
        return optionChainService.getUnderlyings();
    }

    // GET /api/option-chain/expiries?symbol=NIFTY -> ["2026-12-23", ...]
    @GetMapping("/expiries")
    public String expiries(@RequestParam String symbol) {
        return optionChainService.getExpiries(symbol);
    }

    // GET /api/option-chain?symbol=NIFTY&expiry=2026-12-23&strikes=10   (expiry optional: nearest)
    @GetMapping
    public String chain(@RequestParam String symbol,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate expiry,
                        @RequestParam(defaultValue = "10") int strikes) throws Exception {
        return optionChainService.getChain(symbol, expiry, strikes);
    }
}
