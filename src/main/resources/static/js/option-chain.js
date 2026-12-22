// Option chain: pick an underlying and expiry; the table refreshes every few seconds while the tab is visible.
// Each refresh costs the server two Kite quote calls (spot, then the strikes), paced a second apart.

const REFRESH_MS = 5000;
const STORE_KEY = "algodesk.optionChain";

const state = { symbol: null, expiry: null, strikes: 10, auto: true };
let underlyings = null;    // loaded on first use of the search box
let loading = false;
let latestRequest = 0;     // answers to older requests are ignored (the user may have switched symbol)
let shownOnce = false;     // first successful load swaps the "Loading…" status for the table

const el = id => document.getElementById(id);
const compactFormat = new Intl.NumberFormat("en-IN", { notation: "compact", maximumFractionDigits: 1 });
const compact = v => v == null ? "–" : compactFormat.format(v);

// ---------- Remembering the choice (per browser, a convenience only) ----------

function saveChoice() {
    try {
        localStorage.setItem(STORE_KEY, JSON.stringify({ symbol: state.symbol, strikes: state.strikes, auto: state.auto }));
    } catch (e) { /* storage blocked: nothing to remember, the page still works */ }
}

function savedChoice() {
    try {
        return JSON.parse(localStorage.getItem(STORE_KEY)) || {};
    } catch (e) {
        return {};
    }
}

// The URL says what is shown, so a link or a reload opens the same chain
function updateUrl() {
    const params = new URLSearchParams({ symbol: state.symbol });
    if (state.expiry) {
        params.set("expiry", state.expiry);
    }
    history.replaceState(null, "", "/option-chain?" + params);
}

// ---------- Underlying ----------

async function selectUnderlying(symbol, preferredExpiry) {
    state.symbol = symbol;
    state.expiry = null;
    saveChoice();
    markActive("quick-picks", b => b.dataset.symbol === symbol);
    const isQuickPick = [...el("quick-picks").children].some(b => b.dataset.symbol === symbol);
    el("underlying-search").value = isQuickPick ? "" : symbol;
    el("underlying-results").hidden = true;

    showStatus("Loading " + symbol + "…");
    let expiries;
    try {
        expiries = await api("/api/option-chain/expiries?symbol=" + encodeURIComponent(symbol));
    } catch (e) {
        showStatus("Could not load expiries for " + symbol + ".");
        return;
    }
    if (state.symbol !== symbol) {
        return;   // the user picked something else meanwhile
    }
    renderExpiries(expiries);
    if (expiries.length === 0) {
        showStatus("No upcoming option expiries for " + symbol + ".");
        return;
    }
    selectExpiry(expiries.includes(preferredExpiry) ? preferredExpiry : expiries[0]);
}

function renderExpiries(expiries) {
    el("expiries").innerHTML = expiries.map(e =>
        `<button type="button" class="interval" data-expiry="${e}">${expiryLabel(e)}</button>`).join("");
}

// "2026-12-23" -> "23 Dec"; the year only when it isn't this year
function expiryLabel(iso) {
    const d = new Date(iso + "T00:00:00");
    const options = { day: "2-digit", month: "short" };
    if (d.getFullYear() !== new Date().getFullYear()) {
        options.year = "2-digit";
    }
    return d.toLocaleDateString("en-IN", options);
}

function selectExpiry(expiry) {
    state.expiry = expiry;
    markActive("expiries", b => b.dataset.expiry === expiry);
    updateUrl();
    loadChain(true);
}

// ---------- Loading ----------

// force = a new selection (always fetch); otherwise an auto-refresh tick (skip if one is still running)
async function loadChain(force) {
    if (!state.symbol || !state.expiry || (loading && !force)) {
        return;
    }
    loading = true;
    const requestId = ++latestRequest;
    if (force && shownOnce) {
        el("content").classList.add("oc-busy");
    }
    try {
        const params = new URLSearchParams({ symbol: state.symbol, expiry: state.expiry, strikes: state.strikes });
        const chain = await api("/api/option-chain?" + params);
        if (requestId !== latestRequest) {
            return;
        }
        renderChain(chain);
        el("oc-error").hidden = true;
        el("status").hidden = true;
        el("content").hidden = false;
        shownOnce = true;
    } catch (e) {
        if (requestId !== latestRequest) {
            return;
        }
        if (shownOnce) {
            // Keep the last good table on screen; say it's stale
            el("oc-error").textContent = "Could not refresh, showing the last prices. Retrying…";
            el("oc-error").hidden = false;
        } else {
            showStatus("Could not load the option chain. Is the market data available for this expiry?");
        }
    } finally {
        if (requestId === latestRequest) {
            loading = false;
            el("content").classList.remove("oc-busy");
        }
    }
}

function showStatus(text) {
    el("status").textContent = text;
    el("status").hidden = false;
    if (!shownOnce) {
        el("content").hidden = true;
    }
}

// ---------- Rendering ----------

function renderChain(chain) {
    const spot = Number(chain.spot);
    el("oc-symbol").textContent = `${chain.symbol} · ${expiryLabel(chain.expiry)}`;
    el("oc-spot").textContent = number(spot);
    el("oc-atm").textContent = number(chain.atm);
    el("oc-pcr").textContent = chain.pcr == null ? "–" : Number(chain.pcr).toFixed(2);
    el("oc-lot").textContent = chain.lotSize ?? "–";
    el("oc-updated").textContent = "Updated " + new Date().toLocaleTimeString("en-IN", { hour12: false });

    const maxCallOi = Math.max(0, ...chain.rows.map(r => r.ce?.oi || 0));
    const maxPutOi = Math.max(0, ...chain.rows.map(r => r.pe?.oi || 0));

    let html = "";
    let spotLineDrawn = false;
    chain.rows.forEach((r, index) => {
        const strike = Number(r.strike);
        // A thin line where the spot price sits between two strikes
        if (!spotLineDrawn && strike >= spot && index > 0) {
            html += `<tr class="oc-spot-row"><td colspan="9"><span>Spot ${number(spot)}</span></td></tr>`;
            spotLineDrawn = true;
        }
        if (strike >= spot) {
            spotLineDrawn = true;   // spot below the first strike shown: no line
        }
        html += `
            <tr class="${r.strike === chain.atm ? "oc-atm" : ""}">
                ${sideCells(r.ce, strike < spot, maxCallOi, true)}
                <td class="oc-strike">${number(strike)}</td>
                ${sideCells(r.pe, strike > spot, maxPutOi, false)}
            </tr>`;
    });
    el("chain-body").innerHTML = html || `<tr><td colspan="9" class="muted" style="text-align:center">No strikes</td></tr>`;
}

// Calls read outward from the strike (OI on the far left), puts mirror them
function sideCells(s, inTheMoney, maxOi, isCall) {
    const itm = inTheMoney ? " oc-itm" : "";
    if (!s) {
        return `<td class="${itm}"></td>`.repeat(4);
    }
    const bar = maxOi ? Math.round((s.oi || 0) / maxOi * 100) : 0;
    const depth = s.bid != null || s.ask != null ? ` title="Bid ${s.bid ?? "–"} · Ask ${s.ask ?? "–"}"` : "";
    const oi = `<td class="num oc-oi ${isCall ? "call" : "put"}${itm}" style="--bar:${bar}%">${compact(s.oi)}</td>`;
    const volume = `<td class="num${itm}">${compact(s.volume)}</td>`;
    const change = `<td class="num ${pnlClass(s.changePercent)}${itm}">${s.changePercent == null ? "–" : percent(s.changePercent)}</td>`;
    const ltp = `<td class="num oc-ltp${itm}"${depth}>${s.ltp == null ? "–" : number(s.ltp)}</td>`;
    return isCall ? oi + volume + change + ltp : ltp + change + volume + oi;
}

function markActive(groupId, isActive) {
    [...el(groupId).children].forEach(b => b.classList.toggle("active", isActive(b)));
}

// ---------- Search for other underlyings (filtered in the browser: the list is a few hundred names) ----------

async function showMatches() {
    const q = el("underlying-search").value.trim().toUpperCase();
    const results = el("underlying-results");
    if (!q) {
        results.hidden = true;
        return;
    }
    if (!underlyings) {
        try {
            underlyings = await api("/api/option-chain/underlyings");
        } catch (e) {
            return;
        }
    }
    const matches = underlyings.filter(n => n.startsWith(q)).slice(0, 12);
    results.innerHTML = matches.length
        ? matches.map(n => `<li><button type="button" data-symbol="${escapeHtml(n)}"><span class="symbol">${escapeHtml(n)}</span></button></li>`).join("")
        : `<li class="muted small" style="padding:8px 10px">No options for "${escapeHtml(q)}"</li>`;
    results.hidden = false;
}

el("underlying-search").addEventListener("input", showMatches);
el("underlying-search").addEventListener("keydown", e => {
    if (e.key === "Enter") {
        const first = el("underlying-results").querySelector("button");
        if (first) {
            selectUnderlying(first.dataset.symbol);
        }
    } else if (e.key === "Escape") {
        el("underlying-results").hidden = true;
    }
});
el("underlying-results").addEventListener("click", e => {
    const button = e.target.closest("button");
    if (button) {
        selectUnderlying(button.dataset.symbol);
    }
});
document.addEventListener("click", e => {
    if (!e.target.closest(".oc-search")) {
        el("underlying-results").hidden = true;
    }
});

// ---------- Other controls ----------

el("quick-picks").addEventListener("click", e => {
    const button = e.target.closest("button");
    if (button && button.dataset.symbol !== state.symbol) {
        selectUnderlying(button.dataset.symbol);
    }
});

el("expiries").addEventListener("click", e => {
    const button = e.target.closest("button");
    if (button && button.dataset.expiry !== state.expiry) {
        selectExpiry(button.dataset.expiry);
    }
});

el("strike-counts").addEventListener("click", e => {
    const button = e.target.closest("button");
    if (button) {
        state.strikes = Number(button.dataset.strikes);
        markActive("strike-counts", b => b === button);
        saveChoice();
        loadChain(true);
    }
});

function renderAutoButton() {
    const button = el("auto-refresh");
    button.textContent = state.auto ? "Auto-refresh on" : "Auto-refresh off";
    button.setAttribute("aria-pressed", String(state.auto));
    button.classList.toggle("active", state.auto);
}

el("auto-refresh").addEventListener("click", () => {
    state.auto = !state.auto;
    saveChoice();
    renderAutoButton();
    if (state.auto) {
        loadChain(false);
    }
});

// Refresh only while someone is looking: a hidden tab would just burn Kite calls
setInterval(() => {
    if (state.auto && document.visibilityState === "visible") {
        loadChain(false);
    }
}, REFRESH_MS);

document.addEventListener("visibilitychange", () => {
    if (state.auto && document.visibilityState === "visible") {
        loadChain(false);
    }
});

// ---------- Start ----------

(function init() {
    const params = new URLSearchParams(location.search);
    const saved = savedChoice();
    if ([5, 10, 20].includes(saved.strikes)) {
        state.strikes = saved.strikes;
    }
    if (typeof saved.auto === "boolean") {
        state.auto = saved.auto;
    }
    markActive("strike-counts", b => Number(b.dataset.strikes) === state.strikes);
    renderAutoButton();
    selectUnderlying((params.get("symbol") || saved.symbol || "NIFTY").toUpperCase(), params.get("expiry"));
})();
