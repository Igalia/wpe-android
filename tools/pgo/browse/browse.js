// The browse workload of tools/pgo/train (docs/pgo.md): pages like those of everyday browsing, which train the code
// that the benchmarks leave out (fonts and text in many scripts, image decoders, media, forms, storage, Intl).
// index.html?rounds=<n>&label=<label> starts it. Each page runs its part when it is shown, then the next page loads.
// At the end of each round the driver goes back three pages and forward again, and after the last round it posts
// the time it took to /result. The state lives in sessionStorage, so it survives the navigations.
"use strict";

const PAGES = ["article.html", "gallery.html", "list.html", "app.html", "form.html", "video.html"];

const browse = {
    state: null,

    load() {
        this.state = JSON.parse(sessionStorage.getItem("browse") || "null");
    },

    save() {
        sessionStorage.setItem("browse", JSON.stringify(this.state));
    },

    // A beacon, as the page may be leaving.
    post(path, payload) {
        payload.label = this.state ? this.state.label : "browse";
        navigator.sendBeacon(path, new Blob([JSON.stringify(payload)], { type: "application/json" }));
    },

    sleep(ms) {
        return new Promise(resolve => setTimeout(resolve, ms));
    },

    async scrollThrough(steps) {
        for (let i = 0; i < steps; i++) {
            scrollBy({ top: innerHeight * 0.8, behavior: "smooth" });
            await this.sleep(400);
        }
        scrollTo({ top: 0, behavior: "smooth" });
        await this.sleep(600);
    },

    start(params) {
        this.state = { label: params.get("label") || "browse", rounds: parseInt(params.get("rounds") || "3"),
                       round: 0, index: 0, phase: "pages", start: Date.now() };
        this.save();
        this.post("/event", { event: "loaded", width: innerWidth, height: innerHeight });
        location.href = PAGES[0];
    },

    // Called by each page with its part, an async function.
    page(part) {
        addEventListener("pageshow", () => this.shown(part));
    },

    async shown(part) {
        // A page restored from the back/forward cache still has the state of when it was left.
        this.load();
        const state = this.state;
        if (!state)
            return;
        if (state.phase === "back") {
            // Arrived three pages back: go forward to the end of the round.
            state.phase = "forward";
            this.save();
            await this.sleep(1500);
            history.go(3);
            return;
        }
        if (state.phase === "forward") {
            state.round++;
            state.index = 0;
            state.phase = "pages";
            this.save();
            if (state.round >= state.rounds) {
                const seconds = (Date.now() - state.start) / 1000;
                document.title = "done";
                this.post("/result", { benchmark: "browse", score: seconds, rounds: state.rounds });
                return;
            }
            location.href = PAGES[0];
            return;
        }
        const name = location.pathname.split("/").pop();
        if (PAGES[state.index] !== name)
            return;
        const started = performance.now();
        try {
            await part();
        } catch (e) {
            this.post("/event", { event: "error", page: name, message: String(e) });
        }
        // How long the page took to load (until its resources had loaded), for tools/pgo/measure.
        const navigation = performance.getEntriesByType("navigation")[0];
        this.post("/event", { event: "page", page: name, round: state.round,
                              load: navigation ? Math.round(navigation.domComplete - navigation.startTime) : null,
                              ms: Math.round(performance.now() - started) });
        state.index++;
        if (state.index < PAGES.length) {
            this.save();
            location.href = PAGES[state.index];
        } else {
            state.phase = "back";
            this.save();
            history.go(-3);
        }
    },
};
