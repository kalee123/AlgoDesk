package com.app.algodesk.models;

// Our own shape of a live price update, so Kite's SDK type (com.zerodhatech.models.Tick)
// stays inside MarketDataService and never reaches controllers or the browser.
//   time        epoch seconds of the trade (exchange time)
//   volumeToday cumulative volume for the day (0 for indices); a candle's volume is the difference between ticks
public record LiveTick(long instrumentToken, double ltp, long volumeToday, long time) {
}
