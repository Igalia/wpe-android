// Added to MotionMark 1.3.1 by tools/pgo/fetch-benchmarks: starts the benchmark when the page has loaded and posts
// the score to tools/pgo/train when the run ends. Started with index.html?label=<label>.
(function () {
    const label = new URLSearchParams(location.search).get("label") || "run";
    function post(path, payload) {
        payload.label = label;
        fetch(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload) });
    }
    function hookAndStart() {
        if (typeof benchmarkController === "undefined" || typeof benchmarkRunnerClient === "undefined") {
            setTimeout(hookAndStart, 200);
            return;
        }
        const showResults = benchmarkController.showResults;
        benchmarkController.showResults = function () {
            try {
                showResults.apply(benchmarkController, arguments);
            } finally {
                const results = benchmarkRunnerClient.results;
                post("/result", { benchmark: "MotionMark 1.3.1", score: results.score,
                                  lower: results.scoreLowerBound, upper: results.scoreUpperBound });
            }
        };
        post("/event", { event: "loaded", width: innerWidth, height: innerHeight });
        setTimeout(() => benchmarkController.startBenchmark(), 2000);
    }
    window.addEventListener("load", hookAndStart);
})();
