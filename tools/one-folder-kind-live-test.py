#!/usr/bin/env python3
"""The server's move to one folder kind, end to end: a real server on this computer, its real
migration and rollback, and Thoughts Test on an emulator (DefaultFolderMovesLiveServerTest).

    PYTHON tools/one-folder-kind-live-test.py --server DIR --serial emulator-5600 --apks NEW [--released OLD] --output OUT

PYTHON has thoughts-server's packages. DIR is a checkout of thoughts-server; its synthetic Library
(tests/test_one_folder_kind_migration.py) is what the phone sees. NEW and OLD hold app.apk and
test.apk, sandbox builds with -PthoughtsTestServerUrl=http://10.0.2.2:18931. Without --released the
phone follows with NEW; with it, it starts as OLD, meets the migrated server, and is then updated.
Only the sandbox app of an emulator is touched; it is removed and installed again.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

PORT = 18931
PACKAGE = "org.tbend.thoughts.sandbox"
CLASS = "com.gitlab.mudlej.MjPdfReader.data.sync.DefaultFolderMovesLiveServerTest"
RUNNER = PACKAGE + ".test/com.gitlab.mudlej.MjPdfReader.testing.IsolatedTestRunner"
TOKEN = "live-phone-" + "0" * 32


# The synthetic Library, with a note that has no link the migration rewrites, and with the sources in
# the PDFs' manifests, where the phone finds them.
LIBRARY = """
import json, sys
from pathlib import Path
import test_one_folder_kind_migration as t
from thoughts_server.models import Entity, Publication, SourceFile
from thoughts_server.sources import worktree_lock
root = Path(sys.argv[1])
library = t.Library(root, url=sys.argv[2], root=root / "worktree", objects=root / "objects").populate()
with library.session() as session, worktree_lock(library.root):
    library.put(session, library.default + "/notes/plain.md", "# Plain\\n")
    session.flush()
    sources = [dict(path=s.path, sha256=s.sha256, object=s.object_sha256, bytes=library.store.path(s.object_sha256).stat().st_size)
               for s in session.query(SourceFile).filter_by(deleted=False)
               if s.path.startswith((library.default + "/", t.FIRST + "/")) and s.path.endswith((".tex", ".md"))]
    for publication in session.query(Publication):
        manifest = json.loads(library.store.path(publication.source_artifact_sha256).read_bytes())
        manifest.update(sources=sources, agent_proposals=[], proposal_objects=[])
        for segment in manifest["pdf"]["segments"]:
            segment["inputs"] = [dict(source_file=s["path"], source_sha256=s["sha256"], synctex_path=s["path"]) for s in sources]
        publication.source_artifact_sha256 = library.store.put_bytes(session, json.dumps(manifest).encode(), "application/json").sha256
    pdf = session.query(Publication).filter_by(filename=library.deep_name).one().object_sha256
    session.commit()
    comment = {**session.get(Entity, ("logical_comment", "comments", "comment-1")).payload, "comment_id": "comment-live", "thread_root_id": "comment-live",
               "scope": {"state": "pdf_only", "reason": "no_source_link"}}
print(json.dumps(dict(mac=t.APP_TOKEN, comment=comment, default=library.default, first=t.FIRST, apps=t.APPS, solo=t.SOLO, empty=t.EMPTY, done=t.DONE, pdf=library.deep_name,
                      pdf_sha256=pdf, intro_id=library.intro_id)))
"""


def check(condition, what, detail=""):
    print(("ok      " if condition else "FAILED  ") + what + ("" if condition else f": {detail}"), flush=True)
    check.failed += not condition


check.failed = 0


class Server:
    def __init__(self, checkout: Path, root: Path):
        self.root, self.checkout, self.process = root, checkout, None
        shutil.rmtree(root, ignore_errors=True)
        for name in ("state", "objects", "worktree", "home"):
            (root / name).mkdir(parents=True)
        self.log = root / "server.log"
        self.environment = {
            "PATH": os.environ["PATH"], "HOME": str(root / "home"), "LANG": "C.UTF-8", "PYTHONDONTWRITEBYTECODE": "1",
            "PYTHONPATH": f"{checkout / 'src'}:{checkout / 'tests'}", "TMPDIR": os.environ.get("TMPDIR", "/tmp"),
            "THOUGHTS_DATABASE_URL": f"sqlite:///{root / 'state/thoughts.db'}", "THOUGHTS_STATE_ROOT": str(root / "state"),
            "THOUGHTS_OBJECT_ROOT": str(root / "objects"), "THOUGHTS_DOCS_ROOT": str(root / "worktree"),
            "THOUGHTS_WORKTREE_ROOT": str(root / "worktree"), "THOUGHTS_API_HOST": "127.0.0.1", "THOUGHTS_API_PORT": str(PORT),
            "THOUGHTS_BOOTSTRAP_TOKENS": json.dumps({"live-phone": TOKEN}), "THOUGHTS_PROVIDER_SYNC_ENABLED": "false",
        }
        self.facts = json.loads(self.python(LIBRARY, str(root), self.environment["THOUGHTS_DATABASE_URL"]).splitlines()[-1])

    def python(self, code, *arguments):
        return self.run("-c", code, *arguments).stdout

    def run(self, *arguments, codes=(0,)):
        result = subprocess.run([sys.executable, *arguments], env=self.environment, cwd=self.root, capture_output=True, text=True)
        assert result.returncode in codes, result.stdout[-3000:] + result.stderr[-3000:]
        return result

    def start(self):
        self.process = subprocess.Popen([sys.executable, "-c", "from thoughts_server.cli import server_main; server_main()"],
                                        env=self.environment, cwd=self.root, stdout=self.log.open("ab"), stderr=subprocess.STDOUT)
        for _ in range(120):
            assert self.process.poll() is None, self.log.read_text()[-3000:]
            try:
                return self.get("/v1/health")
            except OSError:
                time.sleep(0.5)
        raise AssertionError("The server did not start")

    def stop(self):
        if self.process and self.process.poll() is None:
            self.process.send_signal(signal.SIGTERM)
            self.process.wait(30)
        self.process = None

    def comment(self):
        """The Mac makes a comment: only what arrives as a change has a revision on the phone."""
        self.get("/v1/operations", token=self.facts["mac"], body={"operations": [{
            "operation_id": str(uuid.uuid4()), "device_sequence": 1, "entity_type": "logical_comment", "entity_id": "comment-live",
            "collection": "comments", "base_revision": 0, "client_timestamp": "2026-10-28T10:00:00Z", "payload": self.facts["comment"]}]})

    def get(self, path, raw=False, token=TOKEN, body=None):
        request = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", data=body and json.dumps(body).encode(), headers={
            "Authorization": "Bearer " + token, "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                return response.read() if raw else json.loads(response.read())
        except urllib.error.HTTPError as error:
            error.add_note(error.read().decode(errors="replace"))
            raise

    def text(self, path):
        """A source as the Library has it now; None when it has none."""
        try:
            record = self.get("/v1/sources/" + path)
        except urllib.error.HTTPError as error:
            assert error.code in (404, 410), error
            return None
        return self.get("/v1/objects/" + record["object_sha256"], raw=True).decode()

    def requests(self):
        """What was asked since the last call: (method, path, status)."""
        lines = re.findall(r'"(\w+) (\S+) HTTP/1.1" (\d+)', self.log.read_text()[getattr(self, "read", 0):])
        self.read = len(self.log.read_text())
        return [(method, path.split("?")[0], int(status)) for method, path, status in lines]

    def migration(self, *arguments, codes=(0,)):
        result = self.run("-m", "thoughts_server.migrate_one_folder_kind", "--root", str(self.root / "worktree"), *arguments, codes=codes)
        (self.root / f"migration-{time.time():.0f}.json").write_text(result.stdout)
        return result

    def migrate(self, *options):
        # No build worker runs here: what the phone's Sync asked it to build is cancelled.
        self.python("import sys; from thoughts_server.database import Database; from thoughts_server.models import BuildJob\n"
                    "with Database(sys.argv[1]).session_factory() as s:\n"
                    "    s.query(BuildJob).filter_by(status='queued').update(dict(status='cancelled')); s.commit()",
                    self.environment["THOUGHTS_DATABASE_URL"])
        report = json.loads(self.migration(*options).stdout)
        assert report["blocking"] == [], report["blocking"]
        return json.loads(self.migration(*options, "--apply", report["digest"]).stdout)


class Phone:
    def __init__(self, serial: str, output: Path):
        assert serial.startswith("emulator-"), "Only an emulator"
        self.adb = [os.environ.get("ADB", str(Path.home() / "Library/Android/sdk/platform-tools/adb")), "-s", serial]
        self.output, self.count = output, 0

    def shell(self, *command, **options):
        return subprocess.run([*self.adb, *command], check=True, capture_output=True, timeout=300, **options).stdout.decode(errors="replace")

    def install(self, apks: Path, fresh=False):
        if fresh:
            for package in (PACKAGE + ".test", PACKAGE):
                subprocess.run([*self.adb, "uninstall", package], capture_output=True)
        for name in ("app.apk", "test.apk"):
            self.shell("install", "-r", str(apks / name))
        if fresh:
            self.shell("shell", f"run-as {PACKAGE} mkdir -p files")
            self.shell("shell", f"run-as {PACKAGE} sh -c 'cat > files/test-server.json'",
                       input=json.dumps({"base_url": f"http://10.0.2.2:{PORT}", "token": TOKEN}).encode())

    def step(self, name, /, **arguments):
        self.count += 1
        extras = " ".join(f"-e {key} {shlex.quote(value)}" for key, value in arguments.items())
        result = self.shell("shell", f"am instrument -w -r -e isolation_run_id {uuid.uuid4()} -e class {CLASS}#{name} {extras} {RUNNER}")
        label = f"{self.count:02}-{name}"
        (self.output / f"{label}.txt").write_text(result)
        assert re.search(r"OK \(1 test\)", result), result[-3000:]
        state = json.loads(self.shell("exec-out", "run-as", PACKAGE, "cat", "files/live-state.json"))
        (self.output / f"{label}.json").write_text(json.dumps(state, indent=1))
        if name == "sync":
            print(f"        {label}: {state['sync']} \"{state['message']}\"", flush=True)
        return state

    def picture(self, name):
        """The Library as the user sees it."""
        self.shell("shell", f"am start -W -n {PACKAGE}/com.gitlab.mudlej.MjPdfReader.Launcher")
        time.sleep(6)
        (self.output / f"{name}.png").write_bytes(subprocess.run([*self.adb, "exec-out", "screencap", "-p"], check=True, capture_output=True).stdout)
        self.shell("shell", f"am force-stop {PACKAGE}")


def queue_work(phone: Phone, facts, word):
    """Edits of every kind, made while the server cannot be reached."""
    default, first = facts["default"], facts["first"]
    pdf = facts["pdf"]
    phone.step("editSource", path=default + "/notes/plain.md", pdf=pdf, text=f"{word} plain")
    phone.step("editSource", path=first + "/tex/source/intro.tex", pdf=pdf, text=f"% {word} intro")
    phone.step("editSource", path=default + "/shared/macros.tex", pdf=pdf, text=f"% {word} moved macros", at="start")
    phone.step("editSource", path=first + "/shared/macros.tex", pdf=pdf, text=f"% {word} own macros")
    phone.step("editComment", comment="comment-live", text=f"{word} comment")
    phone.step("addComment", comment=f"live-{word}", pdf=pdf, sha256=facts["pdf_sha256"], text=f"{word} new comment")


def queue_projects(phone: Phone, facts, word):
    phone.step("importPdf", project=facts["apps"], name=f"{word}Paper")
    phone.step("importPdf", project=facts["empty"], name=f"{word}Empty")
    phone.step("createProject", project=f"new:{word}", name=f"Made {word}")
    phone.step("importPdf", project=f"new:{word}", name=f"{word}Own")
    return phone.step("changeProject", project=facts["apps"], action="rename_document",
                      values=f"document_id={facts['intro_id']};name=Renamed {word}")


def nothing_waits(state, when):
    check(state["sync"] == "Synced", f"{when}: Sync succeeds", (state["sync"], state["message"], state["events"][-4:]))
    waiting = [state["unsent_sources"], state["unsent_records"], state["refused"]]
    check(waiting == [[], [], []] and state["pending_project_changes"] == 0, f"{when}: nothing waits on the phone",
          (waiting, state["pending_project_changes"]))


def follows(state, facts, when, imported_before=False):
    """The phone shows the Library in version 6 and has nothing in the old folders, except PDFs that an
    app which did not know version 6 delivered for a Project without an entry: they open from where they are."""
    versions = {project["id"]: project.get("project_configuration", {}).get("schema_version") for project in state.get("projects", [])}
    check(set(versions.values()) == {6}, f"{when}: the Library is shown, every Project in version 6", state.get("projects_error", versions))
    left = [path for path in state["files"] if "/.thoughts/projects/" in path and re.search("/(default|documents)/", path)
            and not (imported_before and path.endswith(".pdf"))]
    check(left == [], f"{when}: no file is left in an old folder", left)
    old = [row for row in state["snapshots"] if row.startswith(".thoughts/projects/") and re.search("/(default|documents)/", row)]
    check(old == [], f"{when}: no stored path names an old folder", old)


def arrived(server: Server, word, when, sources=True, projects=True):
    facts = server.facts
    first = facts["first"]
    check(comment(server) == f"{word} comment", f"{when}: the edited comment arrived", comment(server))
    check(comment(server, f"live-{word}") == f"{word} new comment", f"{when}: the new comment arrived")
    if sources:
        for path, text in {"notes/plain.md": f"{word} plain", "tex/source/intro.tex": f"% {word} intro",
                           "shared/macros.tex": f"% {word} own macros"}.items():
            contents = server.text(f"{first}/{path}") or ""
            check(contents.count(text) == 1, f"{when}: the edit of {path} arrived once", contents)
    if projects:
        names = document_names(server)
        for key, name in {facts["apps"]: f"{word}Paper", facts["empty"]: f"{word}Empty", f"new:{word}": f"{word}Own"}.items():
            check(names.get(key, []).count(name) == 1, f"{when}: the PDF {name} arrived once", names.get(key))
        check(f"Renamed {word}" in names[facts["apps"]], f"{when}: the renamed document arrived", names[facts["apps"]])


def document_names(server: Server):
    return {project["id"]: [document["name"] for document in project["documents"]] for project in server.get("/v1/library/projects")["projects"]}


def comment(server: Server, identity="comment-live"):
    """The contents of a comment as the Library has it now."""
    code = ("import json, sys; from thoughts_server.database import Database; from thoughts_server.models import Entity\n"
            "with Database(sys.argv[1]).session_factory() as s: e = s.get(Entity, ('logical_comment', 'comments', sys.argv[2]))\n"
            "print(json.dumps(e and e.payload['contents']))")
    return json.loads(server.python(code, server.environment["THOUGHTS_DATABASE_URL"], identity).splitlines()[-1])


def quiet(phone: Phone, server: Server, when):
    server.requests()
    state = phone.step("sync")
    nothing_waits(state, when)
    writes = [request for request in server.requests() if request[0] not in ("GET", "HEAD") and request[1] != "/v1/trace-events"]
    print(f"        writes: {writes}")
    check(not [r for r in writes if re.search("sources|operations|projects|imports|objects", r[1])], f"{when}: nothing is sent again", writes)
    return state


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--server", type=Path, required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apks", type=Path, required=True)
    parser.add_argument("--released", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    shutil.rmtree(args.output, ignore_errors=True)
    args.output.mkdir(parents=True)
    server = Server(args.server.resolve(), args.output.resolve() / "server")
    phone = Phone(args.serial, args.output)
    try:
        (released if args.released else migrated)(args, server, phone)
    finally:
        server.stop()
    print(f"{check.failed} checks failed")
    return check.failed != 0


def migrated(args, server: Server, phone: Phone):
    facts = server.facts
    phone.install(args.apks, fresh=True)
    print("== the first Sync, before the migration")
    server.start()
    server.stop()
    blocked = json.loads(server.migration().stdout)["blocking"]
    check(any("live-phone" in json.dumps(reason) for reason in blocked), "the migration waits for the phone's report", blocked)
    server.start()
    server.comment()
    state = phone.step("sync")
    nothing_waits(state, "version 5")
    versions = {project["id"]: project["project_configuration"]["schema_version"] for project in state["projects"]}
    check(versions[facts["apps"]] == 5, "version 5: the Library is shown", versions)
    phone.picture("version-5")
    server.stop()

    print("== edits without a connection, then the migration")
    queue_work(phone, facts, "Offline")
    queue_projects(phone, facts, "Offline")
    state = phone.step("sync")
    check(state["sync"] != "Synced", "offline: Sync does not say that it is done", state["message"])
    check(len(state["unsent_sources"]) == 4 and state["pending_project_changes"] == 5, "offline: everything waits", state)
    applied = server.migrate()
    server.start()
    state = phone.step("sync")
    nothing_waits(state, "migrated")
    follows(state, facts, "migrated")
    arrived(server, "Offline", "migrated")
    check("% Offline moved macros" in (server.text(facts["first"] + "/shared/macros.tex") or ""),
          "migrated: the edit of the old folder's copy arrived too", server.text(facts["first"] + "/shared/macros.tex"))
    phone.picture("version-6")
    quiet(phone, server, "second Sync")

    print("== a rollback after the phone followed")
    server.stop()
    refused = server.migration("--rollback", applied["backup"], codes=(0, 1, 2))
    check(refused.returncode != 0 and "live-phone" in refused.stdout + refused.stderr, "rollback names the phone that followed",
          refused.stdout[-500:] + refused.stderr[-500:])
    server.migration("--rollback", applied["backup"], "--allow-device", "live-phone", "--discard-later-changes")
    server.start()
    check("undid moving" in phone.step("sync")["message"], "rolled back: the phone says why sources wait")
    first = facts["first"]
    phone.step("editSource", path=first + "/notes/a.md", pdf=facts["pdf"], text="Undone a")  # not edited before
    phone.step("editSource", path=first + "/notes/plain.md", pdf=facts["pdf"], text="Undone plain")  # its base is an edit the rollback discarded
    phone.step("addComment", comment="live-Undone", pdf=facts["pdf"], sha256=facts["pdf_sha256"], text="Undone comment")
    phone.step("changeProject", project=facts["apps"], action="rename_document", values=f"document_id={facts['intro_id']};name=Renamed Undone")
    server.requests()
    state = phone.step("sync")
    check("undid moving" in state["message"], "rolled back: it says so again with the edits made since", state["message"])
    check(len(state["unsent_sources"]) == 2 and state["pending_project_changes"] == 1, "rolled back: sources and Project change wait",
          (state["unsent_sources"], state["pending_project_changes"]))
    check(state["unsent_records"] == [] and comment(server, "live-Undone") == "Undone comment", "rolled back: comments go on", state["unsent_records"])
    writes = [r for r in server.requests() if r[0] == "POST" and re.search("sources|projects|imports", r[1])]
    check(writes == [], "rolled back: no source and no Project change is sent", writes)
    phone.picture("rolled-back")
    server.stop()
    server.migrate()
    server.start()
    state = phone.step("sync")
    follows(state, facts, "migrated again")
    nothing_waits(state, "migrated again")
    for name in ("a", "plain"):
        contents = server.text(f"{first}/notes/{name}.md") or ""
        check(contents.count(f"Undone {name}\n") == 1, f"migrated again: the edit of {name}.md made meanwhile arrived once", contents)
    check("Renamed Undone" in document_names(server)[facts["apps"]], "migrated again: the Project change arrived", document_names(server))
    quiet(phone, server, "Sync after it")


def released(args, server: Server, phone: Phone):
    facts = server.facts
    phone.install(args.released, fresh=True)
    print("== the released app, before the migration")
    server.start()
    server.comment()
    # The sample Library has one version 6 Project already, which this app cannot read.
    server.get("/v1/library/projects", token=facts["mac"], body={
        "operation_id": str(uuid.uuid4()), "project_id": facts["done"], "base_revision": 1, "action": "remove"})
    nothing_waits(phone.step("sync"), "version 5")
    server.stop()
    queue_work(phone, facts, "Late")
    queue_projects(phone, facts, "Late")
    server.migrate("--allow-device", "live-phone")
    server.start()
    print("== it was not updated")
    server.requests()
    state = phone.step("sync")
    print(json.dumps({key: state.get(key) for key in ("sync", "message", "events", "projects_error", "pending_project_changes",
                                                      "refused", "unsent_sources", "unsent_records")}, indent=1))
    print("        " + "\n        ".join(map(str, server.requests())))
    phone.picture("not-updated")
    state = phone.step("sync")
    phone.step("editComment", comment="comment-live", text="Late comment")
    print("== the update")
    phone.install(args.apks)
    phone.picture("updated")
    state = phone.step("look")
    print(json.dumps({key: state.get(key) for key in ("projects_error", "pending_project_changes", "refused", "unsent_sources", "unsent_records")}, indent=1))
    state = phone.step("sync")
    nothing_waits(state, "updated")
    follows(state, facts, "updated", imported_before=True)
    arrived(server, "Late", "updated")
    phone.picture("updated-and-synced")
    quiet(phone, server, "second Sync")


if __name__ == "__main__":
    sys.exit(main())
