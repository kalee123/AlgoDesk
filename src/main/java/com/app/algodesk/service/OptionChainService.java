package com.app.algodesk.service;

import com.app.algodesk.appsetup.UrlConstants;
import com.app.algodesk.authentication.RqInfo;
import com.app.algodesk.broker.kite.KiteApiClient;
import com.app.algodesk.entity.InstrumentEntity;
import com.app.algodesk.repository.InstrumentRepository;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static com.app.algodesk.appsetup.FieldConstants.IST;

// Option chain for one underlying + expiry, built from two sources (Kite has no option-chain API):
//   1. our instruments table -> which strikes exist (filled by the daily instrument import, no Kite call)
//   2. Kite quotes           -> spot price, then LTP / OI / volume of the strikes around ATM
@Service
public class OptionChainService {

    static final int MAX_STRIKES = 25;       // 2 x 25 x CE/PE = ~100 contracts, well under Kite's 500 per quote call
    static final long QUOTE_GAP_MS = 1000;   // Kite allows ~1 quote call a second; we make two per refresh

    // Index options are named differently from their spot index; stocks use their own symbol on NSE
    static final Map<String, String> INDEX_SPOT_KEYS = Map.of(
            "NIFTY", "NSE:NIFTY 50",
            "BANKNIFTY", "NSE:NIFTY BANK",
            "FINNIFTY", "NSE:NIFTY FIN SERVICE",
            "MIDCPNIFTY", "NSE:NIFTY MID SELECT",
            "NIFTYNXT50", "NSE:NIFTY NEXT 50",
            "SENSEX", "BSE:SENSEX",
            "BANKEX", "BSE:BANKEX"
    );

    private final InstrumentRepository instrumentRepository;
    private final KiteApiClient kiteApiClient;
    private final RqInfo rqInfo;

    public OptionChainService(InstrumentRepository instrumentRepository, KiteApiClient kiteApiClient, RqInfo rqInfo) {
        this.instrumentRepository = instrumentRepository;
        this.kiteApiClient = kiteApiClient;
        this.rqInfo = rqInfo;
    }

    // ["BANKNIFTY", "NIFTY", "RELIANCE", ...]
    public String getUnderlyings() {
        return new JSONArray(instrumentRepository.findOptionUnderlyings()).toString();
    }

    // ["2026-12-23", "2026-12-30", ...] nearest first
    public String getExpiries(String symbol) {
        return new JSONArray(expiries(normalise(symbol)).stream().map(LocalDate::toString).toList()).toString();
    }

    // expiry null -> nearest expiry
    public String getChain(String symbol, LocalDate expiry, int strikesEachSide) throws Exception {
        String name = normalise(symbol);
        LocalDate chosenExpiry = expiry != null ? expiry : expiries(name).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No options found for " + name));
        int strikes = Math.max(1, Math.min(strikesEachSide, MAX_STRIKES));

        List<InstrumentEntity> contracts = instrumentRepository.findOptionContracts(name, chosenExpiry);
        if (contracts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No " + name + " options expiring " + chosenExpiry);
        }

        // Call 1: spot price, to find ATM
        String spotKey = spotKey(name);
        JSONObject spotQuote = quote(UrlConstants.KITE_QUOTE_LTP_PATH, List.of(spotKey)).optJSONObject(spotKey);
        if (spotQuote == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Kite returned no price for " + spotKey);
        }
        double spot = spotQuote.getDouble("last_price");

        // Call 2: full quotes of the strikes around ATM, all in one request (not one call per contract)
        List<InstrumentEntity> window = strikeWindow(contracts, spot, strikes);
        Thread.sleep(QUOTE_GAP_MS);
        JSONObject quotes = quote(UrlConstants.KITE_QUOTE_PATH, window.stream().map(OptionChainService::quoteKey).toList());

        return buildChain(name, chosenExpiry, spot, window, quotes).toString();
    }

    private List<LocalDate> expiries(String name) {
        return instrumentRepository.findOptionExpiries(name, LocalDate.now(IST));
    }

    // GET /quote?i=NFO:NIFTY24D1924500CE&i=... -> {"NFO:NIFTY24D1924500CE": {...}, ...}
    private JSONObject quote(String path, Collection<String> keys) throws Exception {
        String query = keys.stream()
                .map(k -> "i=" + URLEncoder.encode(k, StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return new JSONObject(kiteApiClient.getData(path + "?" + query, rqInfo.getAccessToken()));
    }

    static String normalise(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "symbol is required, e.g. NIFTY");
        }
        return symbol.trim().toUpperCase();
    }

    static String spotKey(String name) {
        return INDEX_SPOT_KEYS.getOrDefault(name, "NSE:" + name);
    }

    static String quoteKey(InstrumentEntity i) {
        return i.getExchange() + ":" + i.getTradingsymbol();
    }

    // Contracts whose strike is ATM or within 'each' strikes of it (ATM = the strike closest to spot)
    static List<InstrumentEntity> strikeWindow(List<InstrumentEntity> contracts, double spot, int each) {
        List<BigDecimal> strikes = contracts.stream().map(InstrumentEntity::getStrike).distinct().sorted().toList();
        int atm = atmIndex(strikes, spot);
        BigDecimal low = strikes.get(Math.max(0, atm - each));
        BigDecimal high = strikes.get(Math.min(strikes.size() - 1, atm + each));
        return contracts.stream()
                .filter(c -> c.getStrike().compareTo(low) >= 0 && c.getStrike().compareTo(high) <= 0)
                .toList();
    }

    static int atmIndex(List<BigDecimal> sortedStrikes, double spot) {
        int best = 0;
        for (int i = 1; i < sortedStrikes.size(); i++) {
            if (Math.abs(sortedStrikes.get(i).doubleValue() - spot) < Math.abs(sortedStrikes.get(best).doubleValue() - spot)) {
                best = i;
            }
        }
        return best;
    }

    // {symbol, expiry, spot, atm, lotSize, pcr, rows: [{strike, ce: {...}|null, pe: {...}|null}]}
    static JSONObject buildChain(String name, LocalDate expiry, double spot, List<InstrumentEntity> window,
                                 JSONObject quotes) {
        // strike -> [CE, PE]
        TreeMap<BigDecimal, InstrumentEntity[]> byStrike = new TreeMap<>();
        for (InstrumentEntity c : window) {
            InstrumentEntity[] pair = byStrike.computeIfAbsent(c.getStrike(), k -> new InstrumentEntity[2]);
            pair["CE".equals(c.getInstrumentType()) ? 0 : 1] = c;
        }

        List<BigDecimal> strikes = new ArrayList<>(byStrike.keySet());
        BigDecimal atm = strikes.get(atmIndex(strikes, spot));
        long ceOi = 0;
        long peOi = 0;
        JSONArray rows = new JSONArray();
        for (Map.Entry<BigDecimal, InstrumentEntity[]> e : byStrike.entrySet()) {
            JSONObject ce = side(e.getValue()[0], quotes);
            JSONObject pe = side(e.getValue()[1], quotes);
            ceOi += ce == null ? 0 : ce.optLong("oi");
            peOi += pe == null ? 0 : pe.optLong("oi");
            rows.put(new JSONObject()
                    .put("strike", e.getKey().stripTrailingZeros().toPlainString())
                    .put("ce", ce == null ? JSONObject.NULL : ce)
                    .put("pe", pe == null ? JSONObject.NULL : pe));
        }

        Integer lotSize = window.get(0).getLotSize();
        return new JSONObject()
                .put("symbol", name)
                .put("expiry", expiry.toString())
                .put("spot", spot)
                .put("atm", atm.stripTrailingZeros().toPlainString())
                .put("lotSize", lotSize == null ? JSONObject.NULL : lotSize)
                // Put-call ratio of the strikes shown: total PE OI / total CE OI
                .put("pcr", ceOi == 0 ? JSONObject.NULL
                        : BigDecimal.valueOf(peOi).divide(BigDecimal.valueOf(ceOi), 2, RoundingMode.HALF_UP))
                .put("rows", rows);
    }

    // One side of a row. Kite's ohlc.close in a quote is the PREVIOUS day's close.
    static JSONObject side(InstrumentEntity contract, JSONObject quotes) {
        if (contract == null) {
            return null;
        }
        JSONObject side = new JSONObject().put("symbol", contract.getTradingsymbol());
        JSONObject q = quotes.optJSONObject(quoteKey(contract));
        if (q == null) {
            return side;   // Kite leaves out contracts it couldn't quote; the row still shows the strike
        }
        double ltp = q.optDouble("last_price", 0);
        double prevClose = q.optJSONObject("ohlc", new JSONObject()).optDouble("close", 0);
        side.put("ltp", ltp)
                .put("oi", q.optLong("oi"))
                .put("volume", q.optLong("volume"))
                .put("change", prevClose > 0 ? round2(ltp - prevClose) : JSONObject.NULL)
                .put("changePercent", prevClose > 0 ? round2((ltp - prevClose) / prevClose * 100) : JSONObject.NULL);
        JSONObject depth = q.optJSONObject("depth");
        if (depth != null) {
            side.put("bid", firstPrice(depth.optJSONArray("buy")))
                    .put("ask", firstPrice(depth.optJSONArray("sell")));
        }
        return side;
    }

    private static Object firstPrice(JSONArray levels) {
        return levels == null || levels.isEmpty() ? JSONObject.NULL : levels.getJSONObject(0).optDouble("price", 0);
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
