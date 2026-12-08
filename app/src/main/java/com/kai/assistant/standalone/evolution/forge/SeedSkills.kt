package com.kai.assistant.standalone.evolution.forge

/**
 * Built-in personal utility skills. Seeded into filesDir/kai_skills/ when absent.
 */
object SeedSkills {
    val ALL: List<SkillPackage> by lazy { listOf(unitEmiCalculator(), jsonCsvSummarizer()) }

    fun bySlug(slug: String): SkillPackage? = ALL.firstOrNull { it.slug == slug }

    fun unitEmiCalculator(): SkillPackage {
        val slug = "unit-emi-calculator"
        val skillMd = """
            ---
            name: unit-emi-calculator
            description: Compute equated monthly installment (EMI) from principal, annual rate, and tenure months.
            when_to_use: loan EMI mortgage installment monthly payment calculation
            version: 1
            enabled: true
            ---

            Pure math skill. Input JSON: `{ "principal": number, "annualRatePercent": number, "months": number }`.
            Returns `{ "emi": number, "totalPayment": number, "totalInterest": number }` rounded to 2 decimals.
            Does not access business ledgers or network.
        """.trimIndent()

        val scriptJs = """
            function round2(n) {
              return Math.round(n * 100) / 100;
            }
            function run(input) {
              var P = Number(input.principal);
              var annual = Number(input.annualRatePercent);
              var n = Number(input.months);
              if (!(P > 0) || !(n > 0) || !(annual >= 0)) {
                throw new Error("principal, months must be > 0; annualRatePercent >= 0");
              }
              if (annual === 0) {
                var flat = round2(P / n);
                return { emi: flat, totalPayment: round2(flat * n), totalInterest: 0 };
              }
              var r = annual / 12 / 100;
              var pow = Math.pow(1 + r, n);
              var emi = round2(P * r * pow / (pow - 1));
              var total = round2(emi * n);
              return { emi: emi, totalPayment: total, totalInterest: round2(total - P) };
            }
        """.trimIndent()

        val testJs = """
            var cases = [
              {
                name: "zero-rate",
                input: { principal: 120000, annualRatePercent: 0, months: 12 },
                expected: { emi: 10000, totalPayment: 120000, totalInterest: 0 }
              },
              {
                name: "standard-emi",
                input: { principal: 100000, annualRatePercent: 12, months: 12 },
                expected: { emi: 8884.88, totalPayment: 106618.56, totalInterest: 6618.56 }
              }
            ];
        """.trimIndent()

        return SkillPackage(
            slug = slug,
            name = "Unit EMI Calculator",
            skillMd = skillMd,
            scriptJs = scriptJs,
            testJs = testJs,
            version = 1,
            status = SkillPackage.STATUS_PROMOTED,
        )
    }

    fun jsonCsvSummarizer(): SkillPackage {
        val slug = "json-csv-summarizer"
        val skillMd = """
            ---
            name: json-csv-summarizer
            description: Summarize JSON object arrays or CSV text into counts and numeric totals.
            when_to_use: summarize json csv rows totals columns dataset
            version: 1
            enabled: true
            ---

            Input: `{ "format": "json"|"csv", "data": string|array }`.
            Returns `{ "rows": number, "columns": [..], "numericTotals": {..} }`.
            Personal utility only — never reads kai_books / biz_*.
        """.trimIndent()

        val scriptJs = """
            function parseCsv(text) {
              var lines = String(text).replace(/\r\n/g, "\n").replace(/\r/g, "\n").split("\n").filter(function(l) {
                return l.length > 0;
              });
              if (lines.length === 0) return { headers: [], rows: [] };
              var headers = lines[0].split(",").map(function(h) { return h.trim(); });
              var rows = [];
              for (var i = 1; i < lines.length; i++) {
                var cells = lines[i].split(",");
                var obj = {};
                for (var c = 0; c < headers.length; c++) {
                  obj[headers[c]] = (cells[c] !== undefined) ? cells[c].trim() : "";
                }
                rows.push(obj);
              }
              return { headers: headers, rows: rows };
            }
            function summarizeRows(rows) {
              if (!rows || rows.length === 0) {
                return { rows: 0, columns: [], numericTotals: {} };
              }
              var columns = Object.keys(rows[0]);
              var totals = {};
              for (var i = 0; i < rows.length; i++) {
                var row = rows[i];
                for (var k = 0; k < columns.length; k++) {
                  var key = columns[k];
                  var n = Number(row[key]);
                  if (!isNaN(n) && String(row[key]).trim() !== "") {
                    totals[key] = (totals[key] || 0) + n;
                  }
                }
              }
              var rounded = {};
              var keys = Object.keys(totals);
              for (var t = 0; t < keys.length; t++) {
                rounded[keys[t]] = Math.round(totals[keys[t]] * 100) / 100;
              }
              return { rows: rows.length, columns: columns, numericTotals: rounded };
            }
            function run(input) {
              var format = String(input.format || "json").toLowerCase();
              if (format === "csv") {
                var parsed = parseCsv(input.data);
                return summarizeRows(parsed.rows);
              }
              var data = input.data;
              if (typeof data === "string") {
                data = JSON.parse(data);
              }
              if (!Array.isArray(data)) {
                throw new Error("json data must be an array of objects");
              }
              return summarizeRows(data);
            }
        """.trimIndent()

        val testJs = """
            var cases = [
              {
                name: "json-rows",
                input: {
                  format: "json",
                  data: [
                    { item: "A", qty: 2, price: 10 },
                    { item: "B", qty: 3, price: 5 }
                  ]
                },
                expected: {
                  rows: 2,
                  columns: ["item", "qty", "price"],
                  numericTotals: { qty: 5, price: 15 }
                }
              },
              {
                name: "csv-rows",
                input: {
                  format: "csv",
                  data: "name,amount\nalpha,10\nbeta,2.5"
                },
                expected: {
                  rows: 2,
                  columns: ["name", "amount"],
                  numericTotals: { amount: 12.5 }
                }
              }
            ];
        """.trimIndent()

        return SkillPackage(
            slug = slug,
            name = "JSON/CSV Summarizer",
            skillMd = skillMd,
            scriptJs = scriptJs,
            testJs = testJs,
            version = 1,
            status = SkillPackage.STATUS_PROMOTED,
        )
    }
}
