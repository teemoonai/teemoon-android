#!/usr/bin/env python3
"""A chat server for hand checks of the send path and the custom server form. No key, no network; stdlib only.

    python3 tools/probes/turn_server.py --port 8781                              # plain: lists one model, answers
    python3 tools/probes/turn_server.py --port 8782 --redirect http://10.0.2.2:8781   # answers every chat request 307 to there
    python3 tools/probes/turn_server.py --port 8783 --list-delay 12 --chat-delay 12   # slow to list, slow to answer
    python3 tools/probes/turn_server.py --port 8784 --key good --open-list       # its list is open to anyone, a chat needs the key
    python3 tools/probes/turn_server.py --port 8785 --key good --refuse-after 1  # takes the key for one chat request, then 401s it

From the emulator the host is 10.0.2.2, so the address to type is http://10.0.2.2:<port>/v1.

teemoon-ios/tools/fake_sse_server.py stays the server of the streaming suites; this one has the answers that one lacks. Every request
is printed with its path, whether it carried a key (never the key) and the question, so "nothing was sent" is read here and not on
the phone.

--messages answers as an Anthropic-style server does: /v1/messages, its key in x-api-key. What no server here can stand in for is
near.ai's verification: the app asks near.ai's own host, and a fake report fails its first signature.
"""
import argparse, http.server, json, sys, threading, time

T0 = time.time()


def parser():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--host", default="127.0.0.1", help="0.0.0.0 for a phone on the same network")
    p.add_argument("--port", type=int, default=8781)
    p.add_argument("--model", action="append", help="a model to list; again for more")
    p.add_argument("--key", help="the only key taken; without it any key, or none, is")
    p.add_argument("--open-list", action="store_true", help="the model list needs no key")
    p.add_argument("--messages", action="store_true", help="speak /v1/messages, the key in x-api-key")
    p.add_argument("--redirect", metavar="ORIGIN", help="answer chat requests 307 to ORIGIN + the path")
    p.add_argument("--redirect-list", action="store_true", help="with --redirect: the model list too")
    p.add_argument("--list-delay", type=float, default=0, help="seconds before the model list")
    p.add_argument("--chat-delay", type=float, default=0, help="seconds before a chat answer")
    p.add_argument("--delay", type=float, default=0.006, help="seconds between words")
    p.add_argument("--words", type=int, default=60)
    p.add_argument("--refuse-after", type=int, metavar="N", help="answer 401 to every chat request after the first N")
    return p


def question(body):
    """The last thing the user said, in either API's shape."""
    for m in reversed(body.get("messages") or []):
        if m.get("role") == "user":
            c = m.get("content")
            return c if isinstance(c, str) else " ".join(x.get("text", f"[{x.get('type')}]") for x in c or [])
    return ""


def handler(a):
    chats, lock = [0], threading.Lock()

    class H(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *_):
            pass

        def say(self, what):
            key = self.sent_key()
            took = "no key" if not key else "a key" if a.key is None else "the key" if key == a.key else "another key"
            print(f"[{time.time() - T0:6.1f}s] {self.command} {self.path} ({took}) {what}", flush=True)

        def sent_key(self):
            if a.messages:
                return self.headers.get("x-api-key") or ""
            return (self.headers.get("Authorization") or "").removeprefix("Bearer ").strip()

        def reply(self, status, body, **headers):
            raw = json.dumps(body).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            for k, v in headers.items():
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(raw)

        def refused(self):
            self.reply(401, {"error": {"message": "invalid api key", "type": "authentication_error"}})

        def moved(self):
            self.say(f"-> 307 {a.redirect}")
            self.reply(307, {}, Location=a.redirect.rstrip("/") + self.path)

        def do_GET(self):
            # only the API's own list: answering /api/v0/models or /api/tags too made the app take this for lm studio or ollama,
            # which need no key, so a wrong key read "connected" and --open-list tested nothing
            if self.path.split("?")[0] != "/v1/models":
                self.say("-> 404")
                return self.reply(404, {"error": {"message": "not found"}})
            time.sleep(a.list_delay)
            if a.redirect and a.redirect_list:
                return self.moved()
            if a.key and not a.open_list and self.sent_key() != a.key:
                self.say("-> 401")
                return self.refused()
            self.say("-> the list")
            models = a.model or ["turn-server"]
            if a.messages:
                return self.reply(200, {"data": [{"type": "model", "id": m, "display_name": m} for m in models], "has_more": False})
            self.reply(200, {"object": "list", "data": [{"id": m, "object": "model"} for m in models]})

        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
            path = self.path.split("?")[0]
            if not path.endswith("/messages" if a.messages else "/chat/completions"):
                self.say("-> 404")
                return self.reply(404, {"error": {"message": "not found"}})
            with lock:
                chats[0] += 1
                n = chats[0]
            self.say(f"chat request {n}: {question(body)[:80]!r}")
            time.sleep(a.chat_delay)
            if a.redirect:
                return self.moved()
            if (a.key and self.sent_key() != a.key) or (a.refuse_after is not None and n > a.refuse_after):
                self.say(f"chat request {n} -> 401")
                return self.refused()
            self.stream(n)

        def stream(self, n):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Connection", "close")
            self.end_headers()
            self.close_connection = True

            def send(event, data):
                head = f"event: {event}\n" if event else ""
                self.wfile.write(f"{head}data: {data if isinstance(data, str) else json.dumps(data)}\n\n".encode())
                self.wfile.flush()

            try:
                if a.messages:
                    send("message_start", {"type": "message_start", "message": {"id": f"msg_{n}", "type": "message", "role": "assistant", "content": [], "usage": {"input_tokens": 1, "output_tokens": 0}}})
                    send("content_block_start", {"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}})
                for i in range(a.words):
                    text = f"answer {n}: " if i == 0 else f"word{i} "
                    if a.messages:
                        send("content_block_delta", {"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": text}})
                    else:
                        send(None, {"choices": [{"index": 0, "delta": {"content": text}}]})
                    time.sleep(a.delay)
                if a.messages:
                    send("content_block_stop", {"type": "content_block_stop", "index": 0})
                    send("message_delta", {"type": "message_delta", "delta": {"stop_reason": "end_turn"}, "usage": {"output_tokens": a.words}})
                    send("message_stop", {"type": "message_stop"})
                else:
                    send(None, {"choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}]})
                    send(None, "[DONE]")
                self.say(f"chat request {n} -> answered")
            except (BrokenPipeError, ConnectionResetError):
                self.say(f"chat request {n} -> the app hung up")

    return H


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == "__main__":
    args = parser().parse_args()
    print(f"listening on {args.host}:{args.port}", flush=True)
    try:
        Server((args.host, args.port), handler(args)).serve_forever()
    except KeyboardInterrupt:
        sys.exit(0)
