package com.ansu.ai.studio

/**
 * Pure-Kotlin library of rich, offline-ready multi-file starter templates for Ansu Code Studio.
 * All web templates have zero external CDN dependencies so they run immediately on-device.
 */
object CodeTemplates {

    data class TemplateSpec(
        val id: String,
        val displayName: String,
        val description: String,
        val entryFile: String
    )

    val templates: List<TemplateSpec> = listOf(
        TemplateSpec(
            id = "web_app",
            displayName = "Modern Web App",
            description = "Glassmorphic dark/light interactive dashboard with cards, filters, and quick actions.",
            entryFile = "index.html"
        ),
        TemplateSpec(
            id = "todo_app",
            displayName = "Task Manager",
            description = "Persistent localStorage to-do app with priorities, filters, search, and progress stats.",
            entryFile = "index.html"
        ),
        TemplateSpec(
            id = "calculator",
            displayName = "Scientific Calculator",
            description = "Responsive scientific calculator with trig, powers, keyboard input, and history.",
            entryFile = "index.html"
        ),
        TemplateSpec(
            id = "canvas_game",
            displayName = "Neon Dodge Game",
            description = "60fps playable HTML5 Canvas arcade game with touch controls, combos, and high score.",
            entryFile = "index.html"
        ),
        TemplateSpec(
            id = "python_cli",
            displayName = "Python CLI Project",
            description = "Structured Python command-line scaffold with argparse subcommands, tests, and pyproject.toml.",
            entryFile = "main.py"
        ),
        TemplateSpec(
            id = "android_compose",
            displayName = "Jetpack Compose App",
            description = "Material 3 Kotlin Jetpack Compose screen, StateFlow ViewModel, and UiState scaffold.",
            entryFile = "MainScreen.kt"
        )
    )

    fun findTemplate(templateType: String): TemplateSpec {
        val normalized = normalizeTemplateId(templateType)
        return templates.firstOrNull { it.id == normalized } ?: templates.first()
    }

    fun entryFileFor(templateType: String): String = findTemplate(templateType).entryFile

    fun normalizeTemplateId(templateType: String): String {
        val key = templateType.trim().lowercase().replace('-', '_').replace(' ', '_')
        return when {
            key == "web_app" || key == "web" || key == "html" || key == "landing" || key == "dashboard" -> "web_app"
            key == "todo_app" || key == "todo" || key == "tasks" || key == "task_manager" -> "todo_app"
            key == "calculator" || key == "calc" || key == "calculator_app" || key == "scientific_calculator" -> "calculator"
            key == "canvas_game" || key == "game" || key == "arcade" || key == "neon_dodge" -> "canvas_game"
            key == "python_cli" || key == "python" || key == "py" || key == "cli" -> "python_cli"
            key == "android_compose" || key == "compose" || key == "android" || key == "kotlin" -> "android_compose"
            else -> "web_app"
        }
    }

    fun generate(templateType: String, projectName: String): List<Pair<String, String>> {
        val safeName = projectName.trim().ifEmpty { "My Ansu App" }
        return when (normalizeTemplateId(templateType)) {
            "todo_app" -> todoAppFiles(safeName)
            "calculator" -> calculatorFiles(safeName)
            "canvas_game" -> canvasGameFiles(safeName)
            "python_cli" -> pythonCliFiles(safeName)
            "android_compose" -> androidComposeFiles(safeName)
            else -> webAppFiles(safeName)
        }
    }

    private fun webAppFiles(projectName: String): List<Pair<String, String>> {
        val htmlTitle = HtmlPreviewBundler.escapeHtml(projectName)
        val html = """
            <!DOCTYPE html>
            <html lang="en" data-theme="dark">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$htmlTitle</title>
              <link rel="stylesheet" href="styles.css" />
            </head>
            <body>
              <div class="bg-orb orb-1"></div>
              <div class="bg-orb orb-2"></div>
              <main class="shell">
                <header class="topbar glass">
                  <div>
                    <span class="eyebrow">ANSU STUDIO</span>
                    <h1>$htmlTitle</h1>
                  </div>
                  <button id="themeToggle" class="icon-btn" aria-label="Toggle theme">☀️</button>
                </header>

                <section class="hero glass">
                  <p class="subtitle">Offline-ready glassmorphic web app running right on your phone.</p>
                  <div class="counter-row">
                    <button id="decBtn" class="pill-btn">−</button>
                    <div class="counter-display">
                      <span id="counterVal">0</span>
                      <small>ENERGY</small>
                    </div>
                    <button id="incBtn" class="pill-btn primary">+</button>
                  </div>
                  <div class="progress-track"><div id="progressFill" class="progress-fill"></div></div>
                </section>

                <section class="filter-row" id="filterRow">
                  <button class="chip active" data-tag="all">All</button>
                  <button class="chip" data-tag="design">Design</button>
                  <button class="chip" data-tag="logic">Logic</button>
                  <button class="chip" data-tag="ai">AI</button>
                </section>

                <section id="cardGrid" class="grid"></section>

                <section class="glass composer">
                  <input id="noteInput" type="text" placeholder="Add a quick idea card..." />
                  <button id="addCardBtn" class="primary-btn">Add</button>
                </section>
              </main>
              <script src="app.js"></script>
            </body>
            </html>
        """.trimIndent()

        val css = """
            :root {
              --bg: #070b18;
              --fg: #f1f5f9;
              --muted: #94a3b8;
              --glass: rgba(15, 23, 42, 0.68);
              --border: rgba(148, 163, 184, 0.2);
              --accent: #22d3ee;
              --accent-2: #818cf8;
              --shadow: 0 18px 40px rgba(0, 0, 0, 0.35);
            }
            [data-theme="light"] {
              --bg: #eef2ff;
              --fg: #0f172a;
              --muted: #475569;
              --glass: rgba(255, 255, 255, 0.72);
              --border: rgba(15, 23, 42, 0.12);
              --accent: #0284c7;
              --accent-2: #6366f1;
              --shadow: 0 14px 30px rgba(15, 23, 42, 0.12);
            }
            * { box-sizing: border-box; }
            body {
              margin: 0;
              min-height: 100vh;
              background: var(--bg);
              color: var(--fg);
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              overflow-x: hidden;
              transition: background 0.25s ease, color 0.25s ease;
            }
            .bg-orb {
              position: fixed;
              border-radius: 50%;
              filter: blur(70px);
              opacity: 0.45;
              pointer-events: none;
              z-index: 0;
            }
            .orb-1 { width: 240px; height: 240px; background: var(--accent); top: -60px; left: -60px; }
            .orb-2 { width: 280px; height: 280px; background: var(--accent-2); bottom: -80px; right: -80px; }
            .shell {
              position: relative;
              z-index: 1;
              max-width: 560px;
              margin: 0 auto;
              padding: 16px;
              display: flex;
              flex-direction: column;
              gap: 14px;
            }
            .glass {
              background: var(--glass);
              border: 1px solid var(--border);
              border-radius: 20px;
              backdrop-filter: blur(18px);
              -webkit-backdrop-filter: blur(18px);
              box-shadow: var(--shadow);
            }
            .topbar {
              padding: 16px 18px;
              display: flex;
              justify-content: space-between;
              align-items: center;
            }
            .eyebrow {
              font-size: 10px;
              letter-spacing: 0.16em;
              font-weight: 700;
              color: var(--accent);
            }
            h1 { margin: 2px 0 0; font-size: 21px; }
            .icon-btn {
              width: 42px;
              height: 42px;
              border-radius: 14px;
              border: 1px solid var(--border);
              background: transparent;
              font-size: 18px;
              cursor: pointer;
            }
            .hero { padding: 18px; }
            .subtitle { margin: 0 0 14px; color: var(--muted); font-size: 13px; line-height: 1.5; }
            .counter-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
            .counter-display { text-align: center; }
            .counter-display span { display: block; font-size: 38px; font-weight: 800; line-height: 1; }
            .counter-display small { font-size: 10px; letter-spacing: 0.16em; color: var(--muted); }
            .pill-btn {
              width: 54px;
              height: 54px;
              border-radius: 18px;
              border: 1px solid var(--border);
              background: rgba(148, 163, 184, 0.12);
              color: var(--fg);
              font-size: 26px;
              cursor: pointer;
            }
            .pill-btn.primary, .primary-btn {
              background: linear-gradient(135deg, var(--accent), var(--accent-2));
              color: #ffffff;
              border: none;
              font-weight: 700;
            }
            .progress-track {
              margin-top: 14px;
              height: 8px;
              border-radius: 999px;
              background: rgba(148, 163, 184, 0.2);
              overflow: hidden;
            }
            .progress-fill {
              height: 100%;
              width: 0%;
              background: linear-gradient(90deg, var(--accent), var(--accent-2));
              transition: width 0.25s ease;
            }
            .filter-row { display: flex; gap: 8px; overflow-x: auto; padding-bottom: 2px; }
            .chip {
              padding: 8px 14px;
              border-radius: 999px;
              border: 1px solid var(--border);
              background: var(--glass);
              color: var(--muted);
              font-size: 12px;
              font-weight: 600;
              cursor: pointer;
            }
            .chip.active { background: var(--accent); color: #04101d; border-color: transparent; }
            .grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(150px, 1fr)); gap: 10px; }
            .card { padding: 14px; display: flex; flex-direction: column; gap: 6px; }
            .card .tag {
              align-self: flex-start;
              font-size: 10px;
              text-transform: uppercase;
              letter-spacing: 0.08em;
              padding: 3px 8px;
              border-radius: 999px;
              background: rgba(34, 211, 238, 0.16);
              color: var(--accent);
              font-weight: 700;
            }
            .card h3 { margin: 0; font-size: 14px; }
            .card p { margin: 0; font-size: 12px; color: var(--muted); line-height: 1.4; }
            .composer { padding: 10px; display: flex; gap: 8px; }
            .composer input {
              flex: 1;
              min-width: 0;
              border: none;
              background: transparent;
              color: var(--fg);
              padding: 10px;
              font-size: 14px;
              outline: none;
            }
            .primary-btn { padding: 10px 18px; border-radius: 14px; cursor: pointer; }
        """.trimIndent()

        val js = """
            const state = {
              count: Number(localStorage.getItem("ansu_web_count") || 3),
              filter: "all",
              cards: JSON.parse(localStorage.getItem("ansu_web_cards") || "null") || [
                { title: "Glass UI", body: "Blur surfaces with crisp contrast.", tag: "design" },
                { title: "Offline Ready", body: "Zero CDN links needed to run.", tag: "logic" },
                { title: "AI Extensible", body: "Ask Ansu to add any new feature.", tag: "ai" }
              ]
            };

            const counterVal = document.getElementById("counterVal");
            const progressFill = document.getElementById("progressFill");
            const cardGrid = document.getElementById("cardGrid");
            const themeBtn = document.getElementById("themeToggle");

            function save() {
              localStorage.setItem("ansu_web_count", String(state.count));
              localStorage.setItem("ansu_web_cards", JSON.stringify(state.cards));
            }

            function renderCounter() {
              counterVal.textContent = String(state.count);
              progressFill.style.width = Math.min(100, (state.count / 10) * 100) + "%";
            }

            function escapeText(str) {
              const div = document.createElement("div");
              div.textContent = str;
              return div.innerHTML;
            }

            function renderCards() {
              const visible = state.filter === "all"
                ? state.cards
                : state.cards.filter(c => c.tag === state.filter);
              cardGrid.innerHTML = visible.map(c =>
                '<article class="glass card">' +
                  '<span class="tag">' + escapeText(c.tag) + '</span>' +
                  '<h3>' + escapeText(c.title) + '</h3>' +
                  '<p>' + escapeText(c.body) + '</p>' +
                '</article>'
              ).join("");
            }

            document.getElementById("incBtn").addEventListener("click", () => {
              state.count = Math.min(10, state.count + 1);
              save();
              renderCounter();
              console.log("Energy increased to", state.count);
            });

            document.getElementById("decBtn").addEventListener("click", () => {
              state.count = Math.max(0, state.count - 1);
              save();
              renderCounter();
            });

            document.getElementById("filterRow").addEventListener("click", (e) => {
              const chip = e.target.closest(".chip");
              if (!chip) return;
              state.filter = chip.dataset.tag;
              document.querySelectorAll(".chip").forEach(el => el.classList.toggle("active", el === chip));
              renderCards();
            });

            document.getElementById("addCardBtn").addEventListener("click", () => {
              const input = document.getElementById("noteInput");
              const title = input.value.trim();
              if (!title) return;
              state.cards.unshift({ title, body: "Added from live mobile preview.", tag: state.filter === "all" ? "ai" : state.filter });
              input.value = "";
              save();
              renderCards();
            });

            themeBtn.addEventListener("click", () => {
              const root = document.documentElement;
              const next = root.getAttribute("data-theme") === "dark" ? "light" : "dark";
              root.setAttribute("data-theme", next);
              themeBtn.textContent = next === "dark" ? "☀️" : "🌙";
            });

            renderCounter();
            renderCards();
            console.log("Ansu Web App ready.");
        """.trimIndent()

        return listOf("index.html" to html, "styles.css" to css, "app.js" to js)
    }

    private fun todoAppFiles(projectName: String): List<Pair<String, String>> {
        val htmlTitle = HtmlPreviewBundler.escapeHtml(projectName)
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$htmlTitle</title>
              <link rel="stylesheet" href="styles.css" />
            </head>
            <body>
              <main class="app">
                <header>
                  <div>
                    <small>TASK MANAGER</small>
                    <h1>$htmlTitle</h1>
                  </div>
                  <div class="stat-pill" id="statSummary">0/0 done</div>
                </header>

                <div class="progress-wrap">
                  <div class="progress-bar" id="progressBar"></div>
                </div>

                <form id="todoForm" class="composer">
                  <input id="taskInput" type="text" placeholder="What needs to get done?" required />
                  <div class="composer-row">
                    <select id="prioritySelect" aria-label="Priority">
                      <option value="high">High</option>
                      <option value="medium" selected>Medium</option>
                      <option value="low">Low</option>
                    </select>
                    <input id="tagInput" type="text" placeholder="Tag (e.g. work)" maxlength="16" />
                    <button type="submit">Add Task</button>
                  </div>
                </form>

                <div class="toolbar">
                  <input id="searchInput" type="search" placeholder="Search tasks..." />
                  <div class="filters" id="filterTabs">
                    <button data-filter="all" class="active">All</button>
                    <button data-filter="active">Active</button>
                    <button data-filter="done">Done</button>
                  </div>
                </div>

                <ul id="taskList" class="task-list"></ul>
                <footer class="footer">
                  <span id="leftCount">0 remaining</span>
                  <button id="clearDoneBtn" class="ghost">Clear completed</button>
                </footer>
              </main>
              <script src="app.js"></script>
            </body>
            </html>
        """.trimIndent()

        val css = """
            * { box-sizing: border-box; }
            body {
              margin: 0;
              min-height: 100vh;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              background: linear-gradient(160deg, #090e1a 0%, #111827 100%);
              color: #f8fafc;
              padding: 16px;
            }
            .app { max-width: 560px; margin: 0 auto; display: flex; flex-direction: column; gap: 12px; }
            header { display: flex; justify-content: space-between; align-items: flex-end; gap: 10px; }
            header small { color: #38bdf8; letter-spacing: 0.14em; font-weight: 700; font-size: 10px; }
            h1 { margin: 2px 0 0; font-size: 22px; }
            .stat-pill {
              background: rgba(56, 189, 248, 0.15);
              color: #38bdf8;
              padding: 6px 12px;
              border-radius: 999px;
              font-size: 12px;
              font-weight: 700;
            }
            .progress-wrap { height: 6px; border-radius: 999px; background: #1e293b; overflow: hidden; }
            .progress-bar { height: 100%; width: 0%; background: linear-gradient(90deg, #22d3ee, #34d399); transition: width 0.25s ease; }
            .composer {
              background: #131c31;
              border: 1px solid #233252;
              border-radius: 16px;
              padding: 12px;
              display: flex;
              flex-direction: column;
              gap: 10px;
            }
            input, select {
              background: #0b1222;
              color: #f8fafc;
              border: 1px solid #263554;
              border-radius: 10px;
              padding: 10px 12px;
              font-size: 14px;
              outline: none;
            }
            .composer-row { display: flex; gap: 8px; }
            .composer-row select { flex: 0 0 100px; }
            .composer-row input { flex: 1; min-width: 0; }
            .composer-row button {
              background: linear-gradient(135deg, #22d3ee, #6366f1);
              color: #fff;
              border: none;
              border-radius: 10px;
              padding: 10px 14px;
              font-weight: 700;
              cursor: pointer;
            }
            .toolbar { display: flex; flex-direction: column; gap: 8px; }
            .filters { display: flex; gap: 8px; }
            .filters button {
              flex: 1;
              padding: 8px;
              border-radius: 10px;
              border: 1px solid #263554;
              background: #111a2e;
              color: #94a3b8;
              font-weight: 600;
              cursor: pointer;
            }
            .filters button.active { background: #38bdf8; color: #04101d; border-color: transparent; }
            .task-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 8px; }
            .task {
              display: flex;
              align-items: center;
              gap: 10px;
              background: #131c31;
              border: 1px solid #22304d;
              border-left-width: 4px;
              border-radius: 14px;
              padding: 12px;
            }
            .task.prio-high { border-left-color: #f87171; }
            .task.prio-medium { border-left-color: #fbbf24; }
            .task.prio-low { border-left-color: #34d399; }
            .task.done .title { text-decoration: line-through; color: #64748b; }
            .task input[type="checkbox"] { width: 18px; height: 18px; accent-color: #22d3ee; cursor: pointer; }
            .task-body { flex: 1; min-width: 0; }
            .task .title { font-size: 14px; font-weight: 500; word-break: break-word; }
            .task-meta { display: flex; gap: 6px; margin-top: 4px; font-size: 10px; text-transform: uppercase; color: #94a3b8; }
            .del-btn { background: transparent; border: none; color: #64748b; font-size: 18px; cursor: pointer; }
            .empty { text-align: center; padding: 28px 12px; color: #64748b; font-size: 13px; }
            .footer { display: flex; justify-content: space-between; align-items: center; font-size: 12px; color: #94a3b8; }
            .ghost { background: transparent; border: 1px solid #334155; color: #cbd5e1; border-radius: 8px; padding: 6px 10px; cursor: pointer; }
        """.trimIndent()

        val js = """
            const STORAGE_KEY = "ansu_todo_tasks_v1";
            let tasks = JSON.parse(localStorage.getItem(STORAGE_KEY) || "null") || [
              { id: "1", title: "Explore Ansu Code Studio", priority: "high", tag: "intro", done: false },
              { id: "2", title: "Customize colors or add a feature", priority: "medium", tag: "design", done: false }
            ];
            let activeFilter = "all";
            let searchQuery = "";

            const listEl = document.getElementById("taskList");
            const statEl = document.getElementById("statSummary");
            const leftEl = document.getElementById("leftCount");
            const barEl = document.getElementById("progressBar");

            function persist() {
              localStorage.setItem(STORAGE_KEY, JSON.stringify(tasks));
            }

            function render() {
              const total = tasks.length;
              const doneCount = tasks.filter(t => t.done).length;
              statEl.textContent = doneCount + "/" + total + " done";
              leftEl.textContent = (total - doneCount) + " remaining";
              barEl.style.width = total ? ((doneCount / total) * 100) + "%" : "0%";

              const filtered = tasks.filter(t => {
                if (activeFilter === "active" && t.done) return false;
                if (activeFilter === "done" && !t.done) return false;
                if (searchQuery && !(t.title + " " + t.tag).toLowerCase().includes(searchQuery)) return false;
                return true;
              });

              listEl.innerHTML = "";
              if (!filtered.length) {
                const empty = document.createElement("li");
                empty.className = "empty";
                empty.textContent = "No tasks match your filter.";
                listEl.appendChild(empty);
                return;
              }

              filtered.forEach(task => {
                const li = document.createElement("li");
                li.className = "task prio-" + task.priority + (task.done ? " done" : "");

                const cb = document.createElement("input");
                cb.type = "checkbox";
                cb.checked = task.done;
                cb.addEventListener("change", () => {
                  task.done = cb.checked;
                  persist();
                  render();
                });

                const body = document.createElement("div");
                body.className = "task-body";
                const title = document.createElement("div");
                title.className = "title";
                title.textContent = task.title;
                const meta = document.createElement("div");
                meta.className = "task-meta";
                meta.textContent = task.priority + (task.tag ? " • " + task.tag : "");
                body.append(title, meta);

                const del = document.createElement("button");
                del.className = "del-btn";
                del.textContent = "×";
                del.addEventListener("click", () => {
                  tasks = tasks.filter(t => t.id !== task.id);
                  persist();
                  render();
                });

                li.append(cb, body, del);
                listEl.appendChild(li);
              });
            }

            document.getElementById("todoForm").addEventListener("submit", (e) => {
              e.preventDefault();
              const input = document.getElementById("taskInput");
              const title = input.value.trim();
              if (!title) return;
              const priority = document.getElementById("prioritySelect").value;
              const tag = document.getElementById("tagInput").value.trim() || "general";
              tasks.unshift({ id: String(Date.now()), title, priority, tag, done: false });
              input.value = "";
              document.getElementById("tagInput").value = "";
              persist();
              render();
              console.log("Task added:", title);
            });

            document.getElementById("searchInput").addEventListener("input", (e) => {
              searchQuery = e.target.value.trim().toLowerCase();
              render();
            });

            document.getElementById("filterTabs").addEventListener("click", (e) => {
              const btn = e.target.closest("button");
              if (!btn) return;
              activeFilter = btn.dataset.filter;
              document.querySelectorAll("#filterTabs button").forEach(b => b.classList.toggle("active", b === btn));
              render();
            });

            document.getElementById("clearDoneBtn").addEventListener("click", () => {
              tasks = tasks.filter(t => !t.done);
              persist();
              render();
            });

            render();
        """.trimIndent()

        return listOf("index.html" to html, "styles.css" to css, "app.js" to js)
    }

    private fun calculatorFiles(projectName: String): List<Pair<String, String>> {
        val htmlTitle = HtmlPreviewBundler.escapeHtml(projectName)
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$htmlTitle</title>
              <link rel="stylesheet" href="styles.css" />
            </head>
            <body>
              <main class="calc-wrap">
                <div class="calc-header">
                  <h1>$htmlTitle</h1>
                  <button id="historyToggle" class="mini-btn">History</button>
                </div>

                <section class="display">
                  <div id="exprLine" class="expr">&nbsp;</div>
                  <div id="resultLine" class="result">0</div>
                </section>

                <section id="historyPanel" class="history hidden">
                  <div class="history-head">
                    <span>Recent Calculations</span>
                    <button id="clearHistoryBtn" class="mini-btn">Clear</button>
                  </div>
                  <ul id="historyList"></ul>
                </section>

                <section class="keypad" id="keypad">
                  <button class="fn" data-val="sin(">sin</button>
                  <button class="fn" data-val="cos(">cos</button>
                  <button class="fn" data-val="tan(">tan</button>
                  <button class="fn" data-val="sqrt(">√</button>
                  <button class="fn" data-val="log(">log</button>

                  <button class="fn" data-val="(">(</button>
                  <button class="fn" data-val=")">)</button>
                  <button class="fn" data-val="^">xʸ</button>
                  <button class="fn" data-val="pi">π</button>
                  <button class="danger" data-action="back">⌫</button>

                  <button data-val="7">7</button>
                  <button data-val="8">8</button>
                  <button data-val="9">9</button>
                  <button class="op" data-val="/">÷</button>
                  <button class="danger" data-action="clear">AC</button>

                  <button data-val="4">4</button>
                  <button data-val="5">5</button>
                  <button data-val="6">6</button>
                  <button class="op" data-val="*">×</button>
                  <button class="fn" data-val="%">%</button>

                  <button data-val="1">1</button>
                  <button data-val="2">2</button>
                  <button data-val="3">3</button>
                  <button class="op" data-val="-">−</button>
                  <button class="eq" data-action="eval" style="grid-row: span 2;">=</button>

                  <button data-val="0" style="grid-column: span 2;">0</button>
                  <button data-val=".">.</button>
                  <button class="op" data-val="+">+</button>
                </section>
              </main>
              <script src="app.js"></script>
            </body>
            </html>
        """.trimIndent()

        val css = """
            * { box-sizing: border-box; user-select: none; }
            body {
              margin: 0;
              min-height: 100vh;
              background: radial-gradient(circle at top, #172554, #050814 70%);
              color: #f8fafc;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              display: flex;
              justify-content: center;
              align-items: center;
              padding: 12px;
            }
            .calc-wrap {
              width: 100%;
              max-width: 400px;
              background: rgba(15, 23, 42, 0.88);
              border: 1px solid rgba(148, 163, 184, 0.22);
              border-radius: 26px;
              padding: 16px;
              box-shadow: 0 24px 60px rgba(0, 0, 0, 0.5);
            }
            .calc-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; }
            h1 { margin: 0; font-size: 15px; color: #38bdf8; letter-spacing: 0.04em; }
            .mini-btn {
              background: #1e293b;
              color: #cbd5e1;
              border: 1px solid #334155;
              border-radius: 10px;
              padding: 6px 10px;
              font-size: 11px;
              cursor: pointer;
            }
            .display {
              background: #070d1d;
              border: 1px solid #1e293b;
              border-radius: 18px;
              padding: 16px;
              text-align: right;
              margin-bottom: 12px;
              min-height: 92px;
              display: flex;
              flex-direction: column;
              justify-content: flex-end;
            }
            .expr { font-size: 14px; color: #94a3b8; word-break: break-all; min-height: 20px; }
            .result { font-size: 36px; font-weight: 700; word-break: break-all; }
            .history {
              background: #0b1328;
              border: 1px solid #1e293b;
              border-radius: 14px;
              padding: 10px;
              margin-bottom: 12px;
              max-height: 150px;
              overflow-y: auto;
            }
            .hidden { display: none; }
            .history-head { display: flex; justify-content: space-between; align-items: center; font-size: 11px; color: #94a3b8; margin-bottom: 6px; }
            .history ul { list-style: none; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 4px; }
            .history li {
              padding: 6px 8px;
              border-radius: 8px;
              background: #131f3a;
              font-size: 12px;
              display: flex;
              justify-content: space-between;
              cursor: pointer;
            }
            .keypad { display: grid; grid-template-columns: repeat(5, 1fr); gap: 8px; }
            .keypad button {
              border: 1px solid rgba(148, 163, 184, 0.14);
              border-radius: 14px;
              background: #172036;
              color: #f8fafc;
              font-size: 17px;
              font-weight: 600;
              min-height: 50px;
              cursor: pointer;
            }
            .keypad button:active { transform: scale(0.95); }
            .keypad .fn { background: #10192d; color: #93c5fd; font-size: 13px; }
            .keypad .op { background: #1e293b; color: #22d3ee; font-size: 20px; }
            .keypad .danger { background: rgba(239, 68, 68, 0.18); color: #fca5a5; }
            .keypad .eq {
              background: linear-gradient(180deg, #22d3ee, #6366f1);
              color: #fff;
              border: none;
              font-size: 22px;
            }
        """.trimIndent()

        val js = """
            const exprLine = document.getElementById("exprLine");
            const resultLine = document.getElementById("resultLine");
            const historyPanel = document.getElementById("historyPanel");
            const historyList = document.getElementById("historyList");
            let expression = "";
            let history = JSON.parse(localStorage.getItem("ansu_calc_history") || "[]");

            function renderDisplay(res) {
              exprLine.textContent = expression || "\u00a0";
              if (res !== undefined) resultLine.textContent = String(res);
            }

            function renderHistory() {
              historyList.innerHTML = "";
              if (!history.length) {
                const li = document.createElement("li");
                li.textContent = "No calculations yet";
                historyList.appendChild(li);
                return;
              }
              history.slice(0, 12).forEach(item => {
                const li = document.createElement("li");
                const left = document.createElement("span");
                left.textContent = item.expr;
                const right = document.createElement("strong");
                right.textContent = "= " + item.res;
                li.append(left, right);
                li.addEventListener("click", () => {
                  expression = String(item.res);
                  renderDisplay(item.res);
                });
                historyList.appendChild(li);
              });
            }

            function evaluateExpression(raw) {
              const sanitized = raw
                .replace(/\s+/g, "")
                .replace(/pi/g, "Math.PI")
                .replace(/sin\(/g, "Math.sin((Math.PI/180)*")
                .replace(/cos\(/g, "Math.cos((Math.PI/180)*")
                .replace(/tan\(/g, "Math.tan((Math.PI/180)*")
                .replace(/sqrt\(/g, "Math.sqrt(")
                .replace(/log\(/g, "Math.log10(")
                .replace(/%/g, "/100")
                .replace(/\^/g, "**");
              if (!/^[0-9+\-*/().,a-zA-Z\s]*$/.test(sanitized)) {
                throw new Error("Invalid characters");
              }
              // Auto-balance missing closing parens
              const opens = (sanitized.match(/\(/g) || []).length;
              const closes = (sanitized.match(/\)/g) || []).length;
              const balanced = sanitized + ")".repeat(Math.max(0, opens - closes));
              const fn = new Function("return (" + balanced + ")");
              const val = fn();
              if (typeof val !== "number" || !Number.isFinite(val)) {
                throw new Error("Math error");
              }
              return Number(val.toPrecision(12));
            }

            function handleEval() {
              if (!expression.trim()) return;
              try {
                const value = evaluateExpression(expression);
                history.unshift({ expr: expression, res: value });
                history = history.slice(0, 20);
                localStorage.setItem("ansu_calc_history", JSON.stringify(history));
                expression = String(value);
                renderDisplay(value);
                renderHistory();
              } catch (err) {
                resultLine.textContent = "Error";
                console.warn("Calc error:", err.message);
              }
            }

            document.getElementById("keypad").addEventListener("click", (e) => {
              const btn = e.target.closest("button");
              if (!btn) return;
              const action = btn.dataset.action;
              if (action === "clear") {
                expression = "";
                renderDisplay("0");
              } else if (action === "back") {
                expression = expression.slice(0, -1);
                renderDisplay(expression || "0");
              } else if (action === "eval") {
                handleEval();
              } else if (btn.dataset.val) {
                expression += btn.dataset.val;
                renderDisplay(expression);
              }
            });

            document.addEventListener("keydown", (e) => {
              if ("0123456789+-*/().^%".includes(e.key)) {
                expression += e.key;
                renderDisplay(expression);
              } else if (e.key === "Enter" || e.key === "=") {
                e.preventDefault();
                handleEval();
              } else if (e.key === "Backspace") {
                expression = expression.slice(0, -1);
                renderDisplay(expression || "0");
              } else if (e.key === "Escape") {
                expression = "";
                renderDisplay("0");
              }
            });

            document.getElementById("historyToggle").addEventListener("click", () => {
              historyPanel.classList.toggle("hidden");
              renderHistory();
            });
            document.getElementById("clearHistoryBtn").addEventListener("click", () => {
              history = [];
              localStorage.removeItem("ansu_calc_history");
              renderHistory();
            });
            renderHistory();
        """.trimIndent()

        return listOf("index.html" to html, "styles.css" to css, "app.js" to js)
    }

    private fun canvasGameFiles(projectName: String): List<Pair<String, String>> {
        val htmlTitle = HtmlPreviewBundler.escapeHtml(projectName)
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, user-scalable=no" />
              <title>$htmlTitle</title>
              <link rel="stylesheet" href="styles.css" />
            </head>
            <body>
              <div class="hud">
                <div><small>SCORE</small><strong id="score">0</strong></div>
                <div><small>COMBO</small><strong id="combo">x1</strong></div>
                <div><small>BEST</small><strong id="best">0</strong></div>
                <button id="pauseBtn" class="hud-btn" aria-label="Pause">⏸</button>
              </div>
              <canvas id="gameCanvas"></canvas>
              <div id="overlay" class="overlay">
                <h1 id="overlayTitle">$htmlTitle</h1>
                <p id="overlaySub">Drag anywhere or use Left/Right buttons. Catch cyan stars, dodge red meteors!</p>
                <button id="startBtn" class="play-btn">Play Game</button>
              </div>
              <div class="controls">
                <button id="leftBtn" class="ctrl-btn">◀</button>
                <button id="rightBtn" class="ctrl-btn">▶</button>
              </div>
              <script src="game.js"></script>
            </body>
            </html>
        """.trimIndent()

        val css = """
            * { box-sizing: border-box; user-select: none; -webkit-user-select: none; }
            html, body {
              margin: 0;
              width: 100%;
              height: 100%;
              overflow: hidden;
              background: #040714;
              color: #f8fafc;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              touch-action: none;
            }
            #gameCanvas { display: block; width: 100vw; height: 100vh; }
            .hud {
              position: fixed;
              top: 10px;
              left: 12px;
              right: 12px;
              display: flex;
              justify-content: space-between;
              align-items: center;
              pointer-events: none;
              z-index: 4;
              background: rgba(8, 13, 30, 0.55);
              border: 1px solid rgba(56, 189, 248, 0.25);
              backdrop-filter: blur(8px);
              padding: 8px 12px;
              border-radius: 14px;
            }
            .hud div { display: flex; flex-direction: column; }
            .hud small { font-size: 9px; letter-spacing: 0.14em; color: #94a3b8; }
            .hud strong { font-size: 16px; color: #22d3ee; }
            .hud-btn {
              pointer-events: auto;
              border: 1px solid rgba(148, 163, 184, 0.3);
              background: rgba(30, 41, 59, 0.75);
              color: #fff;
              border-radius: 10px;
              width: 36px;
              height: 36px;
              font-size: 16px;
              cursor: pointer;
            }
            .overlay {
              position: fixed;
              inset: 0;
              display: flex;
              flex-direction: column;
              justify-content: center;
              align-items: center;
              text-align: center;
              padding: 24px;
              background: radial-gradient(circle, rgba(15,23,42,0.72), rgba(4,7,20,0.92));
              z-index: 5;
            }
            .overlay.hidden { display: none; }
            .overlay h1 { margin: 0 0 10px; font-size: 30px; color: #22d3ee; text-shadow: 0 0 24px rgba(34,211,238,0.5); }
            .overlay p { max-width: 320px; margin: 0 0 22px; color: #cbd5e1; font-size: 14px; line-height: 1.5; }
            .play-btn {
              border: none;
              border-radius: 999px;
              padding: 14px 32px;
              font-size: 16px;
              font-weight: 800;
              color: #04101d;
              background: linear-gradient(135deg, #22d3ee, #34d399);
              box-shadow: 0 10px 30px rgba(34, 211, 238, 0.35);
              cursor: pointer;
            }
            .controls {
              position: fixed;
              bottom: 18px;
              left: 16px;
              right: 16px;
              display: flex;
              justify-content: space-between;
              pointer-events: none;
              z-index: 4;
            }
            .ctrl-btn {
              pointer-events: auto;
              width: 64px;
              height: 64px;
              border-radius: 50%;
              border: 1px solid rgba(56, 189, 248, 0.35);
              background: rgba(15, 23, 42, 0.55);
              color: #e0f2fe;
              font-size: 22px;
              cursor: pointer;
            }
        """.trimIndent()

        val js = """
            const canvas = document.getElementById("gameCanvas");
            const ctx = canvas.getContext("2d");
            const scoreEl = document.getElementById("score");
            const comboEl = document.getElementById("combo");
            const bestEl = document.getElementById("best");
            const overlay = document.getElementById("overlay");
            const overlayTitle = document.getElementById("overlayTitle");
            const overlaySub = document.getElementById("overlaySub");

            let width = window.innerWidth;
            let height = window.innerHeight;
            let best = Number(localStorage.getItem("ansu_neon_best") || 0);
            bestEl.textContent = String(best);

            const player = { x: width / 2, y: height - 110, r: 22, vx: 0 };
            const keys = { left: false, right: false };
            let stars = [];
            let entities = [];
            let particles = [];
            let score = 0;
            let combo = 1;
            let elapsed = 0;
            let spawnTimer = 0;
            let running = false;
            let paused = false;
            let lastTs = 0;

            function resize() {
              const dpr = Math.min(window.devicePixelRatio || 1, 2);
              width = window.innerWidth;
              height = window.innerHeight;
              canvas.width = Math.floor(width * dpr);
              canvas.height = Math.floor(height * dpr);
              ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
              player.y = height - 110;
              player.x = Math.max(player.r, Math.min(width - player.r, player.x));
              stars = Array.from({ length: 55 }, () => ({
                x: Math.random() * width,
                y: Math.random() * height,
                s: Math.random() * 1.8 + 0.5,
                v: Math.random() * 40 + 20
              }));
            }
            window.addEventListener("resize", resize);
            resize();

            function burst(x, y, color, count) {
              for (let i = 0; i < count; i++) {
                const a = Math.random() * Math.PI * 2;
                const sp = Math.random() * 180 + 40;
                particles.push({
                  x, y,
                  vx: Math.cos(a) * sp,
                  vy: Math.sin(a) * sp,
                  life: 0.45 + Math.random() * 0.25,
                  maxLife: 0.7,
                  color,
                  r: Math.random() * 3.5 + 1.5
                });
              }
            }

            function startGame() {
              entities = [];
              particles = [];
              score = 0;
              combo = 1;
              elapsed = 0;
              spawnTimer = 0;
              paused = false;
              running = true;
              player.x = width / 2;
              scoreEl.textContent = "0";
              comboEl.textContent = "x1";
              overlay.classList.add("hidden");
              lastTs = performance.now();
              console.log("Game started!");
              requestAnimationFrame(loop);
            }

            function gameOver() {
              running = false;
              if (score > best) {
                best = score;
                localStorage.setItem("ansu_neon_best", String(best));
                bestEl.textContent = String(best);
              }
              overlayTitle.textContent = "Game Over";
              overlaySub.textContent = "Score: " + score + " • Best: " + best + ". Tap to fly again!";
              overlay.classList.remove("hidden");
              console.log("Game over. Score:", score);
            }

            function spawnEntity() {
              const isGem = Math.random() < 0.36;
              const diff = 1 + Math.min(2.2, elapsed / 25);
              entities.push({
                kind: isGem ? "gem" : "meteor",
                x: Math.random() * (width - 48) + 24,
                y: -28,
                r: isGem ? 14 : (14 + Math.random() * 14),
                vy: (isGem ? 165 : 195 + Math.random() * 90) * diff,
                rot: Math.random() * Math.PI
              });
            }

            function update(dt) {
              elapsed += dt;
              const moveSpeed = 380;
              if (keys.left) player.x -= moveSpeed * dt;
              if (keys.right) player.x += moveSpeed * dt;
              player.x = Math.max(player.r + 6, Math.min(width - player.r - 6, player.x));

              stars.forEach(st => {
                st.y += st.v * dt;
                if (st.y > height) { st.y = -4; st.x = Math.random() * width; }
              });

              spawnTimer -= dt;
              const interval = Math.max(0.28, 0.72 - elapsed * 0.012);
              if (spawnTimer <= 0) {
                spawnEntity();
                spawnTimer = interval;
              }

              for (let i = entities.length - 1; i >= 0; i--) {
                const e = entities[i];
                e.y += e.vy * dt;
                e.rot += dt * 2.5;
                const dx = e.x - player.x;
                const dy = e.y - player.y;
                const dist = Math.hypot(dx, dy);

                if (dist < e.r + player.r * 0.85) {
                  if (e.kind === "gem") {
                    score += 10 * combo;
                    combo = Math.min(8, combo + 1);
                    scoreEl.textContent = String(score);
                    comboEl.textContent = "x" + combo;
                    burst(e.x, e.y, "#22d3ee", 14);
                    entities.splice(i, 1);
                    continue;
                  } else {
                    burst(player.x, player.y, "#f87171", 28);
                    gameOver();
                    return;
                  }
                }
                if (e.y > height + 40) {
                  if (e.kind === "gem") {
                    combo = 1;
                    comboEl.textContent = "x1";
                  }
                  entities.splice(i, 1);
                }
              }

              for (let i = particles.length - 1; i >= 0; i--) {
                const p = particles[i];
                p.life -= dt;
                p.x += p.vx * dt;
                p.y += p.vy * dt;
                if (p.life <= 0) particles.splice(i, 1);
              }
            }

            function draw() {
              ctx.fillStyle = "#040714";
              ctx.fillRect(0, 0, width, height);

              // Background starfield
              ctx.fillStyle = "rgba(186, 230, 253, 0.7)";
              stars.forEach(st => {
                ctx.beginPath();
                ctx.arc(st.x, st.y, st.s, 0, Math.PI * 2);
                ctx.fill();
              });

              // Entities
              entities.forEach(e => {
                ctx.save();
                ctx.translate(e.x, e.y);
                ctx.rotate(e.rot);
                if (e.kind === "gem") {
                  ctx.fillStyle = "#22d3ee";
                  ctx.shadowColor = "#22d3ee";
                  ctx.shadowBlur = 16;
                  ctx.beginPath();
                  ctx.moveTo(0, -e.r);
                  ctx.lineTo(e.r * 0.85, 0);
                  ctx.lineTo(0, e.r);
                  ctx.lineTo(-e.r * 0.85, 0);
                  ctx.closePath();
                  ctx.fill();
                } else {
                  ctx.fillStyle = "#ef4444";
                  ctx.shadowColor = "#f87171";
                  ctx.shadowBlur = 12;
                  ctx.beginPath();
                  ctx.arc(0, 0, e.r, 0, Math.PI * 2);
                  ctx.fill();
                }
                ctx.restore();
              });

              // Player ship
              ctx.save();
              ctx.translate(player.x, player.y);
              ctx.shadowColor = "#34d399";
              ctx.shadowBlur = 18;
              ctx.fillStyle = "#34d399";
              ctx.beginPath();
              ctx.moveTo(0, -player.r);
              ctx.lineTo(player.r * 0.9, player.r);
              ctx.lineTo(0, player.r * 0.55);
              ctx.lineTo(-player.r * 0.9, player.r);
              ctx.closePath();
              ctx.fill();
              ctx.restore();

              // Particles
              particles.forEach(p => {
                ctx.globalAlpha = Math.max(0, p.life / p.maxLife);
                ctx.fillStyle = p.color;
                ctx.beginPath();
                ctx.arc(p.x, p.y, p.r, 0, Math.PI * 2);
                ctx.fill();
              });
              ctx.globalAlpha = 1;
            }

            function loop(ts) {
              if (!running) return;
              const dt = Math.min(0.05, (ts - lastTs) / 1000);
              lastTs = ts;
              if (!paused) update(dt);
              draw();
              requestAnimationFrame(loop);
            }

            function bindHold(id, prop) {
              const el = document.getElementById(id);
              const set = (v) => { keys[prop] = v; };
              el.addEventListener("pointerdown", () => set(true));
              el.addEventListener("pointerup", () => set(false));
              el.addEventListener("pointercancel", () => set(false));
              el.addEventListener("pointerleave", () => set(false));
            }
            bindHold("leftBtn", "left");
            bindHold("rightBtn", "right");

            canvas.addEventListener("pointermove", (e) => {
              if (running && !paused && (e.buttons > 0 || e.pointerType === "touch")) {
                player.x = e.clientX;
              }
            });

            window.addEventListener("keydown", (e) => {
              if (e.key === "ArrowLeft" || e.key === "a") keys.left = true;
              if (e.key === "ArrowRight" || e.key === "d") keys.right = true;
            });
            window.addEventListener("keyup", (e) => {
              if (e.key === "ArrowLeft" || e.key === "a") keys.left = false;
              if (e.key === "ArrowRight" || e.key === "d") keys.right = false;
            });

            document.getElementById("startBtn").addEventListener("click", startGame);
            document.getElementById("pauseBtn").addEventListener("click", () => {
              if (!running) return;
              paused = !paused;
              document.getElementById("pauseBtn").textContent = paused ? "▶" : "⏸";
            });
            draw();
        """.trimIndent()

        return listOf("index.html" to html, "styles.css" to css, "game.js" to js)
    }

    private fun pythonCliFiles(projectName: String): List<Pair<String, String>> {
        val pkgName = HtmlPreviewBundler.sanitizeFileName(projectName, "ansu_cli").replace('-', '_')
        val mainPy = """
            #!/usr/bin/env python3
            '''Entry point for $projectName CLI.'''

            from __future__ import annotations

            import argparse
            import sys
            from cli.commands import cmd_greet, cmd_status, cmd_todo


            def build_parser() -> argparse.ArgumentParser:
                parser = argparse.ArgumentParser(
                    prog="$pkgName",
                    description="$projectName — lightweight Python CLI built with Ansu Studio",
                )
                sub = parser.add_subparsers(dest="command", required=True)

                greet_p = sub.add_parser("greet", help="Print a friendly greeting")
                greet_p.add_argument("name", nargs="?", default="World", help="Name to greet")
                greet_p.set_defaults(handler=cmd_greet)

                status_p = sub.add_parser("status", help="Show system & Python info")
                status_p.set_defaults(handler=cmd_status)

                todo_p = sub.add_parser("todo", help="Quick local JSON task manager")
                todo_p.add_argument("action", choices=["add", "list"], help="Task action")
                todo_p.add_argument("text", nargs="?", default="", help="Task text when adding")
                todo_p.set_defaults(handler=cmd_todo)

                return parser


            def main(argv: list[str] | None = None) -> int:
                parser = build_parser()
                args = parser.parse_args(argv)
                return int(args.handler(args) or 0)


            if __name__ == "__main__":
                sys.exit(main())
        """.trimIndent()

        val initPy = """
            '''CLI command package for $projectName.'''
        """.trimIndent()

        val commandsPy = """
            from __future__ import annotations

            import json
            import platform
            from argparse import Namespace
            from pathlib import Path

            TASKS_FILE = Path(".ansu_tasks.json")


            def cmd_greet(args: Namespace) -> int:
                print(f"Hello, {args.name}! Running $projectName.")
                return 0


            def cmd_status(_args: Namespace) -> int:
                print(f"Python: {platform.python_version()}")
                print(f"System: {platform.system()} {platform.release()}")
                print(f"Working dir: {Path.cwd()}")
                return 0


            def cmd_todo(args: Namespace) -> int:
                tasks: list[str] = []
                if TASKS_FILE.exists():
                    tasks = json.loads(TASKS_FILE.read_text(encoding="utf-8"))

                if args.action == "add":
                    if not args.text.strip():
                        print("Please provide task text.")
                        return 1
                    tasks.append(args.text.strip())
                    TASKS_FILE.write_text(json.dumps(tasks, indent=2), encoding="utf-8")
                    print(f"Added task #{len(tasks)}: {args.text.strip()}")
                    return 0

                if not tasks:
                    print("No tasks saved yet.")
                else:
                    for i, task in enumerate(tasks, start=1):
                        print(f"{i}. {task}")
                return 0
        """.trimIndent()

        val testPy = """
            import unittest
            from main import build_parser


            class CliTest(unittest.TestCase):
                def test_greet_parse(self):
                    parser = build_parser()
                    args = parser.parse_args(["greet", "Ansu"])
                    self.assertEqual(args.command, "greet")
                    self.assertEqual(args.name, "Ansu")


            if __name__ == "__main__":
                unittest.main()
        """.trimIndent()

        val pyproject = """
            [project]
            name = "$pkgName"
            version = "0.1.0"
            description = "$projectName CLI scaffold generated by Ansu AI Studio"
            requires-python = ">=3.10"

            [project.scripts]
            $pkgName = "main:main"
        """.trimIndent()

        val readme = """
            # $projectName

            Generated with **Ansu AI Code Studio**.

            ## Run in Termux or Desktop
            ```bash
            python3 main.py greet Ansu
            python3 main.py status
            python3 main.py todo add "Ship my first CLI"
            python3 main.py todo list
            python3 -m unittest discover tests
            ```
        """.trimIndent()

        return listOf(
            "main.py" to mainPy,
            "cli/__init__.py" to initPy,
            "cli/commands.py" to commandsPy,
            "tests/test_cli.py" to testPy,
            "pyproject.toml" to pyproject,
            "README.md" to readme
        )
    }

    private fun androidComposeFiles(projectName: String): List<Pair<String, String>> {
        val pkgSlug = HtmlPreviewBundler.sanitizeFileName(projectName, "feature")
            .replace('-', '_')
            .replace('.', '_')
        val packageName = "com.example.$pkgSlug"
        val escapedName = projectName.replace("\"", "\\\"")

        val uiState = """
            package $packageName

            /**
             * Immutable UI state for $escapedName.
             */
            data class MainUiState(
                val title: String = "$escapedName",
                val counter: Int = 0,
                val items: List<String> = listOf(
                    "Material 3 layout",
                    "Unidirectional StateFlow",
                    "Ready for Android Studio"
                ),
                val draftItem: String = ""
            )
        """.trimIndent()

        val viewModel = """
            package $packageName

            import androidx.lifecycle.ViewModel
            import kotlinx.coroutines.flow.MutableStateFlow
            import kotlinx.coroutines.flow.StateFlow
            import kotlinx.coroutines.flow.asStateFlow
            import kotlinx.coroutines.flow.update

            class MainViewModel : ViewModel() {
                private val _uiState = MutableStateFlow(MainUiState())
                val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

                fun increment() = _uiState.update { it.copy(counter = it.counter + 1) }

                fun decrement() = _uiState.update { it.copy(counter = (it.counter - 1).coerceAtLeast(0)) }

                fun onDraftChanged(text: String) = _uiState.update { it.copy(draftItem = text) }

                fun addItem() = _uiState.update { state ->
                    val cleaned = state.draftItem.trim()
                    if (cleaned.isEmpty()) state
                    else state.copy(items = listOf(cleaned) + state.items, draftItem = "")
                }
            }
        """.trimIndent()

        val screen = """
            package $packageName

            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.foundation.layout.padding
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Button
            import androidx.compose.material3.Card
            import androidx.compose.material3.ExperimentalMaterial3Api
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.OutlinedButton
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.material3.TopAppBar
            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.collectAsState
            import androidx.compose.runtime.getValue
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @OptIn(ExperimentalMaterial3Api::class)
            @Composable
            fun MainScreen(viewModel: MainViewModel) {
                val state by viewModel.uiState.collectAsState()

                Scaffold(
                    topBar = { TopAppBar(title = { Text(state.title) }) }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(onClick = viewModel::decrement) { Text("-") }
                                Text(
                                    text = state.counter.toString(),
                                    style = MaterialTheme.typography.headlineMedium
                                )
                                Button(onClick = viewModel::increment) { Text("+") }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = state.draftItem,
                                onValueChange = viewModel::onDraftChanged,
                                modifier = Modifier.weight(1f),
                                label = { Text("New item") },
                                singleLine = true
                            )
                            Button(onClick = viewModel::addItem) { Text("Add") }
                        }

                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.items) { item ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = item,
                                        modifier = Modifier.padding(14.dp),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }
                }
            }
        """.trimIndent()

        val readme = """
            # $projectName (Jetpack Compose)

            Generated with **Ansu AI Code Studio**.

            ## Files
            - `MainScreen.kt` — Material 3 Compose screen using `Scaffold` and `LazyColumn`
            - `MainViewModel.kt` — StateFlow-backed ViewModel with add/increment/decrement actions
            - `UiState.kt` — Immutable `MainUiState` data class

            Export the ZIP and drop these files into your Android Studio project under `app/src/main/java/`.
        """.trimIndent()

        return listOf(
            "MainScreen.kt" to screen,
            "MainViewModel.kt" to viewModel,
            "UiState.kt" to uiState,
            "README.md" to readme
        )
    }
}
