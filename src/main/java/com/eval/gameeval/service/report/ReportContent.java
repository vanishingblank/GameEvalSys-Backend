package com.eval.gameeval.service.report;

import java.util.List;

/** Rendered, anonymous text shared by the detail response and both offline exports. */
public record ReportContent(List<String> executiveSummary, List<String> overallAnalysis,
                            List<String> teachingSuggestions, List<String> facts,
                            List<String> clues, List<String> limitations) {}
