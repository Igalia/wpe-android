// Added to JetStream 2.2 by tools/pgo/fetch-benchmarks: starts the benchmark once it is initialized and posts the
// score to tools/pgo/train when the run ends. Started with index.html?label=<label>.
(function () {
    const label = new URLSearchParams(location.search).get("label") || "run";
    function post(path, payload) {
        payload.label = label;
        fetch(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload) });
    }
    const initialize = JetStream.initialize.bind(JetStream);
    JetStream.initialize = async function () {
        await initialize();
        post("/event", { event: "loaded", width: innerWidth, height: innerHeight });
        setTimeout(() => JetStream.start(), 2000);
    };
    const reportScore = JetStream.reportScoreToRunBenchmarkRunner.bind(JetStream);
    JetStream.reportScoreToRunBenchmarkRunner = async function () {
        const scores = JetStream.benchmarks.map(benchmark => benchmark.score);
        const geomean = Math.exp(scores.reduce((sum, score) => sum + Math.log(score), 0) / scores.length);
        post("/result", { benchmark: "JetStream 2.2", score: geomean });
        return reportScore();
    };
})();
