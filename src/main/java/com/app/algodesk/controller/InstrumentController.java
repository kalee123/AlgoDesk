package com.app.algodesk.controller;

import com.app.algodesk.models.HistoricalDataRequest;
import com.app.algodesk.service.CandleService;
import com.app.algodesk.service.InstrumentService;
import org.json.JSONArray;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

// Errors are turned into JSON responses by ApiExceptionHandler
// (e.g. CandleService throws ResponseStatusException 404 for an unknown instrument)
@RestController
@RequestMapping(value = "/api/instruments", produces = MediaType.APPLICATION_JSON_VALUE)
public class InstrumentController {

    private final InstrumentService instrumentService;
    private final CandleService candleService;

    public InstrumentController(InstrumentService instrumentService, CandleService candleService) {
        this.instrumentService = instrumentService;
        this.candleService = candleService;
    }

    //  /api/instruments/search?q=reli             -> everything, options included
    //  /api/instruments/search?q=nifty&options=false -> no CE/PE contracts
    @GetMapping("/search")
    public String search(@RequestParam(name = "q", defaultValue = "") String q,
                         @RequestParam(name = "options", defaultValue = "true") boolean options) {
        return instrumentService.search(q, options);
    }

    // e.g. /api/instruments/NSE/RELIANCE/candles?interval=5minute&from=2025-01-01&to=2025-03-31
    // Spring fills HistoricalDataRequest from the path variables AND the query parameters by setter name.
    @GetMapping("/{exchange}/{symbol}/candles")
    public String candles(HistoricalDataRequest request) throws Exception {
        // org.json reads the getters: [{time, open, high, low, close, volume}, ...]
        return new JSONArray(candleService.getChartCandles(request)).toString();
    }
}
