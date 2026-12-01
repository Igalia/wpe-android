// Added to Speedometer 3.1 by tools/pgo/fetch-benchmarks: posts the score to tools/pgo/train when the run ends.
// Started with index.html?startAutomatically&iterationCount=<n>&label=<label>.
(function () {
    const label = new URLSearchParams(location.search).get("label") || "run";
    function post(path, payload) {
        payload.label = label;
        fetch(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload) });
    }
    function hook() {
        const client = globalThis.benchmarkClient;
        if (!client) {
            setTimeout(hook, 200);
            return;
        }
        const didFinishLastIteration = client.didFinishLastIteration;
        client.didFinishLastIteration = function () {
            didFinishLastIteration.apply(this, arguments);
            const result = this._computeResults(this._measuredValuesList, "score");
            post("/result", { benchmark: "Speedometer 3.1", score: result.mean, delta: result.delta });
        };
        post("/event", { event: "loaded", width: innerWidth, height: innerHeight });
    }
    hook();
})();
