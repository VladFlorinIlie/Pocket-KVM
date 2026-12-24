"use strict";
// The page of the shared folder. All names come from somebody else, so they only ever get into the page as text.

const API = "../mtp-api/";
const $ = (id) => document.getElementById(id);
let path = [];
let items = null; // What the page shows, null before the first answer
let free = 0;
let asked = 0;

function make(tag, text, props) {
	const el = Object.assign(document.createElement(tag), props);
	if (text !== undefined) {
		el.textContent = text;
	}
	return el;
}

function size(n) {
	const units = ["bytes", "KB", "MB", "GB"];
	let i = 0;
	while (n >= 1024 && i < units.length - 1) {
		n /= 1024;
		i++;
	}
	return `${i && n < 10 ? n.toFixed(1) : Math.round(n)} ${units[i]}`;
}

const address = (names) => API + "files/" + names.map(encodeURIComponent).join("/");

function problem(text) {
	$("problem").textContent = text;
	$("problem").hidden = !text;
}

function why(status) {
	switch (status) {
		case 0: return "PiKVM doesn't answer";
		case 409: return "there is something else with that name";
		case 413: case 500: case 507: return "there is no room for it";
		default: return `PiKVM says no (${status})`;
	}
}

// PiKVM shows its login page when it no longer knows this browser
function answered(status) {
	if (status === 401 || status === 403) {
		location.reload();
	}
	return status >= 200 && status < 300;
}

async function ask(what) {
	const r = await fetch(API + what, {cache: "no-store", redirect: "error"});
	if (!answered(r.status)) {
		throw r.status;
	}
	return await r.json();
}

async function refresh() {
	const mine = ++asked;
	try {
		const list = await ask("list?path=" + encodeURIComponent(path.join("/")));
		const state = await ask("state");
		if (mine !== asked) {
			return;
		}
		const shared = state.functions.some((f) => f.name === "ffs.usb0" && f.plugged);
		$("state").textContent = shared ? "The other computer sees this folder now." : "The other computer doesn't see this folder now. Start sharing in Pocket KVM on Windows or Linux.";
		free = list.free;
		$("room").textContent = `${size(list.free)} of ${size(list.size)} free`;
		list.items.sort((a, b) => b.folder - a.folder || a.name.localeCompare(b.name, undefined, {numeric: true}) || (a.name < b.name ? -1 : 1));
		// What has the focus or is being pressed shouldn't be replaced without a reason
		if (JSON.stringify(list.items) !== JSON.stringify(items)) {
			items = list.items;
			show();
		}
	} catch (e) {
		if (mine !== asked) {
			return;
		}
		if (e === 404 && path.length) {
			go([]); // Somebody deleted this folder
		} else {
			$("state").textContent = e === 404 || e === 502 ? "The shared folder isn't running on PiKVM." : "PiKVM doesn't answer.";
		}
	}
}

function go(to) {
	path = to;
	items = null;
	problem("");
	showPath();
	refresh();
}

function showPath() {
	const parts = ["All files", ...path].map((name, i) => {
		const b = make("button", name, {type: "button", onclick: () => go(path.slice(0, i))});
		if (i === path.length) {
			b.setAttribute("aria-current", "location");
		}
		return b;
	});
	$("path").replaceChildren(...parts.flatMap((b, i) => i ? [make("span", "/", {className: "small"}), b] : [b]));
	document.querySelectorAll("#path .small").forEach((s) => { s.style.alignSelf = "center"; });
}

function show() {
	const rows = items.map((item) => {
		const li = make("li");
		const name = make("div", undefined, {className: "name"});
		if (item.folder) {
			name.append(make("button", item.name, {type: "button", onclick: () => go([...path, item.name])}));
		} else {
			name.append(make("a", item.name, {href: address([...path, item.name]), download: item.name}));
			name.append(make("span", `${size(item.size)}, ${new Date(item.changed).toLocaleString()}`, {className: "small"}));
		}
		const del = make("button", "Delete", {type: "button", onclick: () => remove(item)});
		del.setAttribute("aria-label", `Delete ${item.name}`);
		li.append(name, del);
		return li;
	});
	$("list").replaceChildren(...(rows.length ? rows : [make("li", "Nothing in here yet.", {className: "empty"})]));
}

async function remove(item) {
	if (!confirm(item.folder ? `Delete "${item.name}" and everything in it?` : `Delete "${item.name}"?`)) {
		return;
	}
	problem("");
	let status = 0;
	try {
		status = (await fetch(address([...path, item.name]) + (item.folder ? "/" : ""), {method: "DELETE"})).status;
	} catch (e) {
		// It stays 0
	}
	if (!answered(status) && status !== 404) {
		problem(`"${item.name}" isn't deleted: ${why(status)}.`);
	}
	refresh();
}

// A name that Windows can have as well
function allowed(name) {
	// eslint-disable-next-line no-control-regex
	const s = name.replace(/[<>:"/\\|?*\u0000-\u001f]/g, "_").replace(/[. ]+$/, "") || "_";
	return /^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i.test(s) ? "_" + s : s;
}

// One after another, so that the free space is known
let queue = Promise.resolve();

function upload(files) {
	problem("");
	const into = path;
	for (const file of files) {
		const li = make("li");
		const text = make("div", undefined, {className: "name"});
		const note = make("span", "Waiting", {className: "small"});
		const bar = make("progress", undefined, {max: 1, value: 0});
		const cancel = make("button", "Cancel", {type: "button"});
		const job = {cancelled: false, request: null};
		cancel.onclick = () => {
			job.cancelled = true;
			job.request?.abort();
			li.remove();
		};
		text.append(allowed(file.name), note, bar);
		li.append(text, cancel);
		$("uploads").append(li);
		queue = queue.then(() => job.cancelled ? undefined : send(file, into, job, note, bar)).then((bad) => {
			li.remove();
			if (bad) {
				problem(`"${file.name}" isn't uploaded: ${bad}.`);
			}
		});
	}
}

async function send(file, into, job, note, bar) {
	const name = allowed(file.name);
	try {
		const there = await ask("list?path=" + encodeURIComponent(into.join("/")));
		const old = there.items.find((i) => i.name.toLowerCase() === name.toLowerCase());
		if (old?.folder) {
			return "there is a folder with that name";
		}
		// The old one stays until the new one is complete
		if (file.size > there.free) {
			return `it has ${size(file.size)}, and ${size(there.free)} are free`;
		}
		if (old && !confirm(`"${old.name}" is there already. Replace it?`)) {
			return null;
		}
		if (job.cancelled) {
			return null;
		}
		const status = await new Promise((done) => {
			const r = job.request = new XMLHttpRequest();
			r.upload.onprogress = (e) => {
				bar.value = file.size ? e.loaded / file.size : 1;
				note.textContent = `${size(e.loaded)} of ${size(file.size)}`;
			};
			r.onload = () => done(r.status);
			r.onerror = () => done(0);
			r.onabort = () => done(null);
			r.open("PUT", address([...into, old ? old.name : name]));
			r.setRequestHeader("Content-Type", "application/octet-stream");
			r.send(file);
		});
		return status === null || answered(status) ? null : why(status);
	} catch (e) {
		return e === 404 ? "the folder is gone" : why(typeof e === "number" ? e : 0);
	} finally {
		refresh();
	}
}

$("files").onchange = () => {
	upload([...$("files").files]);
	$("files").value = "";
};
$("upload").onkeydown = (e) => {
	if (e.key === "Enter" || e.key === " ") {
		e.preventDefault();
		$("files").click();
	}
};
addEventListener("beforeunload", (e) => {
	if ($("uploads").children.length) {
		e.preventDefault();
	}
});

go([]);
setInterval(() => document.hidden || refresh(), 3000);
