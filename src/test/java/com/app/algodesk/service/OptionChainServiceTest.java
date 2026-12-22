package com.app.algodesk.service;

import com.app.algodesk.entity.InstrumentEntity;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptionChainServiceTest {

    // NIFTY CE + PE every 50 points from 24300 to 24700 (9 strikes, 18 contracts)
    private static List<InstrumentEntity> niftyContracts() {
        List<InstrumentEntity> list = new ArrayList<>();
        for (int strike = 24300; strike <= 24700; strike += 50) {
            list.add(contract(strike, "CE"));
            list.add(contract(strike, "PE"));
        }
        return list;
    }

    private static InstrumentEntity contract(int strike, String type) {
        InstrumentEntity i = new InstrumentEntity();
        i.setExchange("NFO");
        i.setTradingsymbol("NIFTY26D23" + strike + type);
        i.setStrike(new BigDecimal(strike + ".0000"));   // the DB column has 4 decimals
        i.setInstrumentType(type);
        i.setLotSize(75);
        return i;
    }

    @Test
    void atmIsTheStrikeClosestToSpot() {
        List<BigDecimal> strikes = List.of(new BigDecimal("24400"), new BigDecimal("24450"), new BigDecimal("24500"));
        assertEquals(2, OptionChainService.atmIndex(strikes, 24513.4));
        assertEquals(1, OptionChainService.atmIndex(strikes, 24470));
    }

    @Test
    void windowKeepsAtmAndNStrikesEachSide() {
        List<InstrumentEntity> window = OptionChainService.strikeWindow(niftyContracts(), 24513.4, 2);

        // ATM 24500, two each side: 24400..24600 -> 5 strikes x CE/PE
        assertEquals(10, window.size());
        assertTrue(window.stream().allMatch(c -> c.getStrike().intValue() >= 24400 && c.getStrike().intValue() <= 24600));
    }

    @Test
    void windowStopsAtTheEdgeOfTheChain() {
        // Spot far below every strike: ATM is the lowest strike, so only the strikes above it remain
        List<InstrumentEntity> window = OptionChainService.strikeWindow(niftyContracts(), 20000, 2);
        assertEquals(6, window.size());   // 24300, 24350, 24400
    }

    @Test
    void buildsRowsWithBothSidesAndPcr() {
        List<InstrumentEntity> window = OptionChainService.strikeWindow(niftyContracts(), 24513.4, 0);   // ATM only
        // Shape of Kite's full /quote data
        JSONObject quotes = new JSONObject("""
                {
                  "NFO:NIFTY26D2324500CE": {"last_price": 140, "volume": 5000, "oi": 100000,
                                            "ohlc": {"close": 112}, "depth": {"buy": [{"price": 139.5}], "sell": [{"price": 140.5}]}},
                  "NFO:NIFTY26D2324500PE": {"last_price": 75, "volume": 3000, "oi": 150000, "ohlc": {"close": 100}}
                }""");

        JSONObject chain = OptionChainService.buildChain("NIFTY", LocalDate.of(2026, 12, 23), 24513.4, window, quotes);

        assertEquals("24500", chain.getString("atm"));
        assertEquals(75, chain.getInt("lotSize"));
        assertEquals(0, new BigDecimal("1.50").compareTo(chain.getBigDecimal("pcr")));   // 150000 / 100000

        JSONArray rows = chain.getJSONArray("rows");
        assertEquals(1, rows.length());
        JSONObject row = rows.getJSONObject(0);
        assertEquals("24500", row.getString("strike"));

        JSONObject ce = row.getJSONObject("ce");
        assertEquals(140, ce.getDouble("ltp"));
        assertEquals(28, ce.getDouble("change"));
        assertEquals(25, ce.getDouble("changePercent"));
        assertEquals(139.5, ce.getDouble("bid"));

        JSONObject pe = row.getJSONObject("pe");
        assertEquals(-25, pe.getDouble("changePercent"));
        assertFalse(pe.has("bid"), "no depth in the quote -> no bid/ask");
    }

    @Test
    void contractKiteDidNotQuoteStillShowsItsStrike() {
        List<InstrumentEntity> window = OptionChainService.strikeWindow(niftyContracts(), 24500, 0);
        JSONObject chain = OptionChainService.buildChain("NIFTY", LocalDate.of(2026, 12, 23), 24500, window, new JSONObject());

        JSONObject ce = chain.getJSONArray("rows").getJSONObject(0).getJSONObject("ce");
        assertEquals("NIFTY26D2324500CE", ce.getString("symbol"));
        assertFalse(ce.has("ltp"));
        assertTrue(chain.isNull("pcr"), "no OI at all -> no PCR");
    }

    @Test
    void indexOptionsMapToTheirSpotIndex() {
        assertEquals("NSE:NIFTY 50", OptionChainService.spotKey("NIFTY"));
        assertEquals("BSE:SENSEX", OptionChainService.spotKey("SENSEX"));
        assertEquals("NSE:RELIANCE", OptionChainService.spotKey("RELIANCE"));
    }
}
