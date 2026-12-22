(() => {
    const api = "/api/delivery/foundation";
    const node = id => document.getElementById(id);
    const fields = {
        organization: [["name", "组织名称"], ["feishuId", "飞书组织 ID"], ["kingdeeCode", "金蝶组织编码"]],
        departments: [["name", "部门名称"], ["code", "内部部门编码"], ["feishuId", "飞书部门 ID"], ["kingdeeCode", "金蝶部门编码"]],
        people: [["name", "姓名"], ["employeeNo", "工号"], ["departmentCode", "内部部门编码"], ["feishuId", "飞书用户 ID"], ["kingdeeCode", "金蝶员工编码"]]
    };
    let snapshot = null, draft = null, editing = false, busy = false;

    const message = text => node("foundation-result").textContent = text;
    const clone = data => structuredClone(data);

    function renderTable(key, rows) {
        const body = node("foundation-" + key);
        body.replaceChildren();
        for (const [index, record] of rows.entries()) {
            const row = body.insertRow();
            for (const [keyName, label] of fields[key]) {
                const cell = row.insertCell();
                if (editing) {
                    const input = document.createElement("input");
                    input.type = "text";
                    input.disabled = busy;
                    input.maxLength = 128;
                    input.value = record[keyName] || "";
                    input.setAttribute("aria-label", label + " " + (index + 1));
                    input.oninput = () => record[keyName] = input.value.trim();
                    cell.append(input);
                } else {
                    cell.textContent = record[keyName] || "—";
                }
            }
            if (editing && key !== "organization") {
                const button = document.createElement("button");
                button.className = "secondary small";
                button.textContent = "删除";
                button.disabled = busy;
                button.onclick = () => { rows.splice(index, 1); render(); };
                row.insertCell().append(button);
            }
        }
    }

    function render() {
        if (!draft) return;
        node("foundation-mode").value = draft.mode;
        node("foundation-mode").disabled = !editing || busy;
        node("foundation-state").textContent =
            (draft.mode === "TEST" ? "自定义测试数据 · 真实建单禁用" : "已核实真实映射") +
            " · 1 个组织 / " + draft.departments.length + " 个部门 / " + draft.people.length + " 名人员 · 版本 " + snapshot.revision;
        renderTable("organization", [draft.organization]);
        renderTable("departments", draft.departments);
        renderTable("people", draft.people);
        document.querySelectorAll(".foundation-row-action").forEach(element => element.hidden = !editing);
        for (const id of ["foundation-add-department", "foundation-add-person", "foundation-save", "foundation-cancel"]) {
            node(id).hidden = !editing;
            node(id).disabled = busy;
        }
        node("foundation-edit").hidden = editing;
        for (const id of ["foundation-edit", "foundation-reload", "foundation-import", "foundation-export"]) {
            node(id).disabled = busy;
        }
    }

    async function responseBody(response) {
        if (response.ok) return response.json();
        let error;
        try { error = await response.json(); } catch {}
        throw new Error(error?.message || ("请求失败 " + response.status));
    }

    async function load(force = false) {
        if (busy || (!force && snapshot)) return;
        busy = true;
        try {
            snapshot = await responseBody(await fetch(api, {cache: "no-store"}));
            draft = clone(snapshot.data);
            editing = false;
            message("基础数据已读取");
        } catch (error) {
            message("读取失败：" + error.message);
        } finally {
            busy = false;
            render();
        }
    }

    async function save() {
        if (!snapshot || !draft || busy || !editing) return;
        busy = true;
        render();
        try {
            const body = {revision: snapshot.revision, data: draft};
            snapshot = await responseBody(await fetch(api, {method: "PUT",
                headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)}));
            draft = clone(snapshot.data);
            editing = false;
            message("已整体保存，并更新公共编码映射");
        } catch (error) {
            message("保存失败：" + error.message);
        } finally {
            busy = false;
            render();
        }
    }

    function add(key) {
        if (!editing || busy) return;
        draft[key].push(Object.fromEntries(fields[key].map(([name]) => [name, ""])));
        render();
    }

    function exportDirectory() {
        if (!draft) return;
        const url = URL.createObjectURL(new Blob([JSON.stringify(draft, null, 2) + "\n"], {type: "application/json"}));
        const link = document.createElement("a");
        link.href = url;
        link.download = "foundation-directory.json";
        link.click();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    }

    async function importDirectory(file) {
        if (!file || busy) return;
        if (!snapshot) await load();
        if (!snapshot) return;
        try {
            const imported = JSON.parse(await file.text());
            const data = imported.data || imported;
            if (!["TEST", "VERIFIED"].includes(data.mode) || !data.organization || !Array.isArray(data.departments)
                || !Array.isArray(data.people) || [...data.departments, ...data.people].some(x => !x || typeof x !== "object")) {
                throw new Error("文件应包含 mode、organization、departments、people");
            }
            draft = data;
            editing = true;
            render();
            message("已导入预览，请检查全部内容并点击保存并整体替换");
        } catch (error) {
            message("导入失败：" + error.message);
        }
    }

    node("foundation-reload").onclick = () => load(true);
    node("foundation-edit").onclick = () => {
        if (!snapshot) return;
        editing = true;
        render();
        message("正在编辑，保存后更新整套映射");
    };
    node("foundation-cancel").onclick = () => {
        draft = clone(snapshot.data);
        editing = false;
        render();
        message("已取消未保存修改");
    };
    node("foundation-mode").onchange = event => { draft.mode = event.target.value; };
    node("foundation-add-department").onclick = () => add("departments");
    node("foundation-add-person").onclick = () => add("people");
    node("foundation-save").onclick = save;
    node("foundation-export").onclick = exportDirectory;
    node("foundation-import").onchange = async event => {
        await importDirectory(event.target.files[0]);
        event.target.value = "";
    };
    window.loadFoundation = load;
})();
