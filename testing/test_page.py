"""Uses the shared folder's page in PiKVM's web interface like a person does, in Chrome. Run by testing/run-page.sh."""
import os
import pathlib
import sys
import tempfile

from playwright.sync_api import expect, sync_playwright

URL = "http://localhost:8080"
SHARE = pathlib.Path(os.environ["SHARE"])
PROFILE = pathlib.Path(os.environ["PROFILE"])
PICTURES = os.environ.get("PICTURES")
EVIL = "<img src=x onerror=alert(1)>.html"


def names(page):  # type: ignore
    return page.locator("#list .name > :first-child").all_text_contents()


def main() -> None:
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=os.environ.get("CHROME"), channel=None if os.environ.get("CHROME") else "chrome")
        context = browser.new_context(viewport={"width": 390, "height": 800}, accept_downloads=True)
        page = context.new_page()
        wrong: list = []
        page.on("pageerror", lambda e: wrong.append(str(e)))
        page.on("console", lambda m: wrong.append(m.text) if m.type == "error" and "404" not in m.text and "401" not in m.text else None)
        asked: list = []
        yes = [True]
        page.on("dialog", lambda d: (asked.append(d.message), d.accept() if yes[0] else d.dismiss()))
        there = lambda n: expect(page.locator("#list").get_by_text(n, exact=True)).to_be_visible(timeout=8000)
        gone = lambda n: expect(page.locator("#list").get_by_text(n, exact=True)).to_have_count(0, timeout=8000)

        # Only with PiKVM's login
        page.goto(URL + "/mtp-share/")
        assert page.url.rstrip("/").endswith("/login"), page.url
        assert context.request.post(URL + "/api/auth/login", form={"user": "admin", "passwd": "admin"}).ok
        wrong.clear()

        # Empty, and nobody over there sees it
        page.goto(URL + "/mtp-share/")
        expect(page.locator("#list")).to_contain_text("Nothing in here yet")
        expect(page.locator("#state")).to_contain_text("doesn't see")
        expect(page.locator("#room")).to_contain_text("free")
        (PROFILE / "ffs.usb0").symlink_to(PROFILE)
        expect(page.locator("#state")).to_have_text("The other computer sees this folder now.", timeout=8000)

        # The other computer puts something in, with names that mean no good
        (SHARE / "from there.txt").write_text("theirs")
        (SHARE / EVIL).write_text("<script>alert(2)</script>")
        (SHARE / "100% #1 & ș?.txt").write_text("odd")
        (SHARE / "sub").mkdir()
        (SHARE / "sub" / "deep.txt").write_text("deep")
        there("from there.txt")
        assert names(page)[0] == "sub" and sorted(names(page)[1:]) == sorted([EVIL, "100% #1 & ș?.txt", "from there.txt"]), names(page)
        assert not page.locator("#list img").count()
        for (name, text) in (("from there.txt", "theirs"), ("100% #1 & ș?.txt", "odd"), (EVIL, "<script>alert(2)</script>")):
            with page.expect_download() as d:
                page.locator("#list").get_by_text(name, exact=True).click()
            assert pathlib.Path(d.value.path()).read_text() == text, name
        assert page.url.endswith("/mtp-share/"), "it left the page"

        with tempfile.TemporaryDirectory() as tmp:
            def file(name: str, data: bytes) -> str:
                path = pathlib.Path(tmp, name)
                path.write_bytes(data)
                return str(path)

            # Uploads, several at once
            big = os.urandom(20_000_000)
            page.set_input_files("#files", [file("a.bin", big), file("CON", b"1"), file("what? is: it.txt", b"2")])
            there("what_ is_ it.txt")
            there("_CON")
            assert (SHARE / "a.bin").read_bytes() == big and (SHARE / "_CON").read_bytes() == b"1"
            expect(page.locator("#uploads li")).to_have_count(0)

            # Over one that is there: only after asking
            yes[0] = False
            page.set_input_files("#files", [file("From there.txt", b"mine")])
            page.wait_for_timeout(1500)
            assert (SHARE / "from there.txt").read_text() == "theirs" and "Replace" in asked[-1], asked
            yes[0] = True
            page.set_input_files("#files", [file("From there.txt", b"mine")])
            page.wait_for_timeout(1500)
            assert (SHARE / "from there.txt").read_text() == "mine" and not (SHARE / "From there.txt").exists()
            page.set_input_files("#files", [file("sub", b"x")])
            expect(page.locator("#problem")).to_contain_text("there is a folder with that name")

            # Into a folder, and one that disappears meanwhile
            page.locator("#list").get_by_text("sub", exact=True).click()
            there("deep.txt")
            page.set_input_files("#files", [file("b.txt", b"b")])
            there("b.txt")
            assert (SHARE / "sub" / "b.txt").read_text() == "b"
            if PICTURES:
                page.get_by_role("button", name="All files").click()
                there("a.bin")
                page.screenshot(path=PICTURES + "/page-phone.png")
                page.locator("#list").get_by_text("sub", exact=True).click()
                there("deep.txt")
            for f in (SHARE / "sub").iterdir():
                f.unlink()
            (SHARE / "sub").rmdir()
            there("a.bin")

            # Cancelled: nothing stays
            slow = context.new_cdp_session(page)
            slow.send("Network.enable")
            slow.send("Network.emulateNetworkConditions", {"offline": False, "latency": 0, "downloadThroughput": -1, "uploadThroughput": 500_000})
            page.set_input_files("#files", [file("never.bin", big)])
            expect(page.locator("#uploads")).to_contain_text(" of ", timeout=8000)
            page.locator("#uploads button").click()
            slow.send("Network.emulateNetworkConditions", {"offline": False, "latency": 0, "downloadThroughput": -1, "uploadThroughput": -1})
            page.wait_for_timeout(1500)
            assert not (SHARE / "never.bin").exists() and not page.locator("#uploads li").count()

        (SHARE / "old.txt").write_text("old")
        there("old.txt")

        # Deleting asks as well
        yes[0] = False
        page.get_by_role("button", name="Delete old.txt").click()
        page.wait_for_timeout(500)
        assert (SHARE / "old.txt").exists() and asked[-1] == 'Delete "old.txt"?'
        yes[0] = True
        page.get_by_role("button", name="Delete old.txt").click()
        gone("old.txt")
        (SHARE / "full").mkdir()
        (SHARE / "full" / "x").write_text("x")
        there("full")
        page.get_by_role("button", name="Delete full").click()
        gone("full")
        assert not (SHARE / "full").exists()

        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "wider than a phone"
        if PICTURES:
            page.set_viewport_size({"width": 1100, "height": 760})
            page.screenshot(path=PICTURES + "/page-desktop.png")

        # Signed out meanwhile: back to the login
        assert not wrong, wrong
        assert context.request.post(URL + "/api/auth/logout").ok
        page.wait_for_url("**/login*", timeout=8000)
        browser.close()
    print("The page: fine")


if __name__ == "__main__":
    sys.exit(main())
