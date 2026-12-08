import { useEffect, useRef, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Activity, Check, Download, FileText, RefreshCw, Send, X } from "lucide-react";
import {
  decideReportDocument,
  getPayrollReport,
  getReportDocument,
  listPendingReportDocuments,
  openPayrollReportFile,
  submitPayrollForecast,
  submitReportDocument,
  type PayrollForecastInput,
} from "./lib/api";

const rubles = new Intl.NumberFormat("ru-RU", {
  style: "currency",
  currency: "RUB",
  maximumFractionDigits: 0,
});

export function ReportsPage() {
  const [months, setMonths] = useState("12");
  const [simulations, setSimulations] = useState("10000");
  const [growth, setGrowth] = useState("5");
  const [volatility, setVolatility] = useState("15");
  const [seed, setSeed] = useState("67322");
  const [reportId, setReportId] = useState("");
  const [documentId, setDocumentId] = useState("");
  const [notice, setNotice] = useState("");
  const client = useQueryClient();
  const documentPanel = useRef<HTMLElement>(null);

  useEffect(() => {
    if (documentId) documentPanel.current?.focus();
  }, [documentId]);

  const pendingDocuments = useQuery({
    queryKey: ["pending-report-documents"],
    queryFn: listPendingReportDocuments,
  });

  const submit = useMutation({
    mutationFn: (input: PayrollForecastInput) => submitPayrollForecast(input),
    onSuccess: (value) => {
      setReportId(value.id);
      setDocumentId("");
      setNotice(value.cached ? "Reused a matching report." : "Report queued.");
    },
    onError: (error) => setNotice(error.message),
  });
  const report = useQuery({
    queryKey: ["payroll-report", reportId],
    queryFn: () => getPayrollReport(reportId),
    enabled: Boolean(reportId),
    refetchInterval: (query) => {
      const state = query.state.data?.state;
      return state === "COMPLETED" || state === "FAILED" ? false : 1000;
    },
  });
  const document = useQuery({
    queryKey: ["report-document", documentId],
    queryFn: () => getReportDocument(documentId),
    enabled: Boolean(documentId),
  });
  const transfer = useMutation({
    mutationFn: () => submitReportDocument(reportId),
    onSuccess: (value) => {
      setDocumentId(value.id);
      setNotice("Sent to mock 1C.");
      client.invalidateQueries({ queryKey: ["pending-report-documents"] });
      client.invalidateQueries({ queryKey: ["report-document", value.id] });
    },
    onError: (error) => setNotice(error.message),
  });
  const decide = useMutation({
    mutationFn: (decision: "APPROVED" | "REJECTED") =>
      decideReportDocument(documentId, decision),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ["report-document", documentId] });
      setNotice("Mock 1C decision recorded.");
      client.invalidateQueries({ queryKey: ["pending-report-documents"] });
    },
    onError: (error) => setNotice(error.message),
  });
  const download = useMutation({
    mutationFn: (format: "csv" | "pdf") => openPayrollReportFile(reportId, format),
    onError: (error) => setNotice(error.message),
  });

  function runReport(event: FormEvent) {
    event.preventDefault();
    setNotice("");
    submit.mutate({
      months: Number(months),
      simulations: Number(simulations),
      annualGrowthPercent: Number(growth),
      annualVolatilityPercent: Number(volatility),
      seed: Number(seed),
    });
  }

  const valid = Number.isInteger(Number(months)) && Number(months) >= 1 && Number(months) <= 36 &&
    Number.isInteger(Number(simulations)) && Number(simulations) >= 100 && Number(simulations) <= 50_000 &&
    Number(growth) >= -100 && Number(growth) <= 200 &&
    Number(volatility) >= 0 && Number(volatility) <= 100 &&
    Number.isSafeInteger(Number(seed));
  const result = report.data;
  const state = result?.state ?? "—";

  return (
    <>
      <div className="page-heading">
        <div>
          <div className="eyebrow">
            <span className="eyebrow-icon"><Activity size={14} /></span> REPORTS & DOCUMENT FLOW
          </div>
          <h1>Payroll scenarios</h1>
          <p>Generate a payroll forecast. You can download the report or send it to mock 1C.</p>
        </div>
        <span className="endpoint-chip">POST /orgdirectory/reports/payroll-forecast</span>
      </div>

      {notice && (
        <div className={`notice ${notice.includes(":") || notice.includes("failed") ? "notice-error" : ""}`}>
          <span>{notice}</span>
          <button aria-label="Dismiss notification" onClick={() => setNotice("")}><X size={15} /></button>
        </div>
      )}

      <section className="panel results-panel report-result-panel">
        <div className="panel-head">
          <h2>Documents awaiting approval</h2>
          <button className="button secondary" onClick={() => pendingDocuments.refetch()} disabled={pendingDocuments.isFetching}>
            <RefreshCw size={15} /> Refresh
          </button>
        </div>
        {pendingDocuments.isPending && <p>Loading documents…</p>}
        {pendingDocuments.isError && <p className="report-error">{pendingDocuments.error.message}</p>}
        {pendingDocuments.data?.length === 0 && <p>No documents awaiting approval.</p>}
        {!!pendingDocuments.data?.length && (
          <div className="table-wrap">
            <table>
              <thead><tr><th>Document</th><th>Submitted</th><th>Action</th></tr></thead>
              <tbody>
                {pendingDocuments.data.map((item) => (
                  <tr key={item.id}>
                    <td className="mono">{item.externalReference}</td>
                    <td>{new Date(item.createdAt).toLocaleString()}</td>
                    <td>
                      <button className="button secondary" onClick={() => {
                        setReportId(item.reportId);
                        setDocumentId(item.id);
                        setNotice("");
                      }}>
                        Open document
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <div className="directory-grid report-grid">
        <section className="panel query-panel">
          <div className="panel-head">
            <div>
              <h2>Forecast assumptions</h2>
              <p>Forecasts use the current data revision. Repeat submissions with the same inputs and revision reuse the report.</p>
            </div>
            <span className="endpoint-chip">XML</span>
          </div>
          <form onSubmit={runReport}>
            <div className="form-grid report-form-grid">
              <label>
                Forecast months
                <input type="number" min="1" max="36" value={months} onChange={(e) => setMonths(e.target.value)} required />
              </label>
              <label>
                Monte Carlo scenarios
                <input type="number" min="100" max="50000" step="100" value={simulations} onChange={(e) => setSimulations(e.target.value)} required />
              </label>
              <label>
                Annual growth (%)
                <input type="number" min="-100" max="200" step="0.1" value={growth} onChange={(e) => setGrowth(e.target.value)} required />
              </label>
              <label>
                Annual volatility (%)
                <input type="number" min="0" max="100" step="0.1" value={volatility} onChange={(e) => setVolatility(e.target.value)} required />
              </label>
              <label className="report-seed">
                Random seed
                <input type="number" value={seed} onChange={(e) => setSeed(e.target.value)} required />
              </label>
            </div>
            <div className="report-actions">
              <button className="button primary" type="submit" disabled={!valid || submit.isPending}>
                <FileText size={15} /> {submit.isPending ? "Submitting…" : "Generate report"}
              </button>
            </div>
          </form>
          <div className="endpoint-preview">
            <span>WORKLOAD</span>
            <code>{Number(months) * Number(simulations) || 0} payroll samples per request</code>
          </div>
        </section>

        <div className="directory-aside">
          <div className="info-card">
            <span className="info-icon"><Activity size={18} /></span>
            <h3>How the forecast works</h3>
            <p>The forecast treats salaries as monthly amounts in rubles. It uses the growth and volatility you enter because it has no salary history.</p>
            <span className="tiny-code">p05 · median · p95</span>
          </div>
          <div className="info-card endpoint-info">
            <span className="info-icon"><RefreshCw size={18} /></span>
            <h3>Report limits</h3>
            <p>At most 36 months, 50,000 scenarios, and 100 queued reports. Each replica runs one CPU worker.</p>
          </div>
        </div>
      </div>

      {reportId && (
        <section className="panel results-panel report-result-panel">
          <div className="panel-head">
            <div>
              <h2>Report {reportId.slice(0, 8)}</h2>
              <p>Source revision {result?.sourceRevision ?? "—"} · created {result?.createdAt ?? "—"}</p>
            </div>
            <span className={`status-pill report-state report-state-${state.toLowerCase()}`}>
              <i /> {report.isFetching ? "Refreshing" : state}
            </span>
          </div>
          {report.isError && <div className="report-error">{report.error.message}</div>}
          {result?.error && <div className="report-error">{result.error}</div>}
          {result?.state === "COMPLETED" && (
            <>
              <div className="report-summary">
                <div><span>Starting monthly payroll</span><strong>{rubles.format(result.monthlyPayrollRub ?? 0)}</strong></div>
                <div><span>Employees included</span><strong>{result.employeesWithSalary ?? 0}</strong></div>
                <div><span>Salary missing</span><strong>{result.employeesWithoutSalary ?? 0}</strong></div>
                <div><span>Invalid salary excluded</span><strong>{result.employeesWithInvalidSalary ?? 0}</strong></div>
              </div>
              <p className="report-disclaimer">{result.disclaimer}</p>
              <div className="report-downloads">
                <button className="button secondary" onClick={() => download.mutate("csv")} disabled={download.isPending}>
                  <Download size={15} /> Download CSV
                </button>
                <button className="button secondary" onClick={() => download.mutate("pdf")} disabled={download.isPending}>
                  <Download size={15} /> Download PDF
                </button>
                <button className="button primary" onClick={() => transfer.mutate()} disabled={transfer.isPending}>
                  <Send size={15} /> {transfer.isPending ? "Sending…" : "Send to mock 1C"}
                </button>
              </div>
              <div className="table-wrap">
                <table>
                  <thead><tr><th>Month</th><th>Mean</th><th>P05</th><th>Median</th><th>P95</th></tr></thead>
                  <tbody>
                    {result.points.map((point) => (
                      <tr key={point.month}>
                        <td>{point.month}</td><td>{rubles.format(point.meanRub)}</td>
                        <td>{rubles.format(point.p05Rub)}</td><td>{rubles.format(point.medianRub)}</td>
                        <td>{rubles.format(point.p95Rub)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </>
          )}
          {(state === "QUEUED" || state === "RUNNING") && (
            <div className="loading report-loading"><RefreshCw className="spin" size={17} /> {state === "QUEUED" ? "Waiting for a worker…" : "Running the scenario simulation…"}</div>
          )}
          {state === "FAILED" && <div className="report-error">The worker could not finish this report.</div>}
        </section>
      )}

      {documentId && (
        <section className="panel results-panel document-panel" ref={documentPanel} tabIndex={-1}>
          <div className="panel-head">
            <div><h2>Document workflow</h2><p>Mock adapter for a future 1C integration</p></div>
            <span className="status-pill"><i /> {document.data?.state ?? "Loading"}</span>
          </div>
          {document.isError && <div className="report-error">{document.error.message}</div>}
          {document.data && (
            <div className="document-content">
              <div><span>Document reference</span><strong className="mono">{document.data.externalReference}</strong></div>
              {document.data.state === "SUBMITTED" ? (
                <div className="report-downloads">
                  <button className="button primary" onClick={() => decide.mutate("APPROVED")} disabled={decide.isPending}><Check size={15} /> Approve in demo</button>
                  <button className="button secondary" onClick={() => decide.mutate("REJECTED")} disabled={decide.isPending}><X size={15} /> Reject in demo</button>
                </div>
              ) : <p className="report-disclaimer">Decision: {document.data.state}</p>}
            </div>
          )}
        </section>
      )}

      <div className="footnote"><Activity size={14} /> Report metadata and queue state live in PostgreSQL; private files are served from S3-compatible storage.</div>
    </>
  );
}
