"""Exercise the real Nginx template with isolated fake Blue/Green upstreams."""
import http.client
import pathlib
import subprocess
import tempfile
import time
import unittest
import uuid

TEMPLATE = pathlib.Path(__file__).with_name("tring-router.conf.template")
IMAGE = "nginx:1.30.9"


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


class RouterPrefixTest(unittest.TestCase):
    def test_prefixed_and_unprefixed_paths_survive_slot_switch(self):
        prefix = "tring-router-test-" + uuid.uuid4().hex[:10]
        network, router = prefix + "-net", prefix + "-router"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            router_dir = root / "router"
            router_dir.mkdir()
            conf = router_dir / "default.conf"
            app_names = {slot: prefix + "-" + slot for slot in ("blue", "green")}
            started = []
            docker("network", "create", network)
            try:
                def render(slot):
                    conf.write_text(TEMPLATE.read_text(encoding="utf-8")
                                    .replace("__TRING_APP__", app_names[slot])
                                    .replace("__TRING_SLOT__", slot), encoding="utf-8", newline="\n")
                for slot, app_name in app_names.items():
                    app_dir = root / slot
                    app_dir.mkdir()
                    (app_dir / "default.conf").write_text(
                        'server { listen 8080; client_max_body_size 3m; location / { '
                        f'return 200 "{slot}|$request_method|$request_uri|$http_x_forwarded_prefix|$http_x_forwarded_proto";'
                        ' } }\n', encoding="utf-8", newline="\n")
                    docker("run", "-d", "--name", app_name, "--network", network,
                           "--mount", f"type=bind,source={app_dir},target=/etc/nginx/conf.d,readonly", IMAGE)
                    started.append(app_name)
                render("blue")
                docker("run", "-d", "--name", router, "--network", network, "-p", "127.0.0.1::8080",
                       "--mount", f"type=bind,source={router_dir},target=/etc/nginx/conf.d,readonly", IMAGE)
                started.append(router)
                port = int(docker("port", router, "8080/tcp").rsplit(":", 1)[1])
                def request(path, method="GET", data=None):
                    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                    try:
                        conn.request(method, path, body=data, headers={"X-Forwarded-Proto": "https"})
                        response = conn.getresponse()
                        return response.status, response.getheader("X-Tring-Slot"), response.read().decode()
                    finally:
                        conn.close()
                def await_slot(slot):
                    for _ in range(30):
                        try:
                            if request("/ping")[1] == slot:
                                return
                        except (OSError, http.client.HTTPException):
                            pass
                        time.sleep(0.5)
                    self.fail(f"{slot} router did not become ready")
                for slot in ("blue", "green"):
                    if slot == "green":
                        render(slot)
                        docker("exec", router, "nginx", "-t")
                        docker("exec", router, "nginx", "-s", "reload")
                    await_slot(slot)
                    self.assertEqual(request("/ping"), (200, slot, f"{slot}|GET|/ping||https"))
                    self.assertEqual(request("/dday/ping"), (200, slot, f"{slot}|GET|/ping|/dday|https"))
                    self.assertEqual(request("/dday/holidays?year=2027&month=1"),
                                     (200, slot, f"{slot}|GET|/holidays?year=2027&month=1|/dday|https"))
                    self.assertEqual(request("/dday/ddays", "POST", b"fixture"),
                                     (200, slot, f"{slot}|POST|/ddays|/dday|https"))
            finally:
                for name in reversed(started):
                    subprocess.run(["docker", "rm", "-f", name], check=False, stdout=subprocess.DEVNULL)
                subprocess.run(["docker", "network", "rm", network], check=False, stdout=subprocess.DEVNULL)


if __name__ == "__main__":
    unittest.main()
