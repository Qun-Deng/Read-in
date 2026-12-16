"""Loopback-only BGE experiment. No downloads, remote code or request logging."""
from hashlib import file_digest
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path

import torch
from transformers import AutoModelForSequenceClassification, AutoTokenizer

root = Path(os.environ["LOCALAPPDATA"]) / "Read-in/readin-epub-v1/bge-rerank-2cfc18c"
with (root / "model.safetensors").open("rb") as f:
    if file_digest(f, "sha256").hexdigest() != "ced967c45fd1902eb92716c9ceeca7c95a936770ea9db611f5a841b926e33fbd":
        raise ValueError("unexpected BGE reranker snapshot")
tokenizer = AutoTokenizer.from_pretrained(root, local_files_only=True)
model = AutoModelForSequenceClassification.from_pretrained(
    root, local_files_only=True, use_safetensors=True, dtype=torch.float16
).cuda().eval()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def read_body(self):
        self.connection.settimeout(10)
        if self.headers.get("Transfer-Encoding", "").lower() != "chunked":
            size = int(self.headers.get("Content-Length", 0))
            return self.rfile.read(size) if 0 < size <= 1_000_000 else None
        body = bytearray()
        while True:
            size = int(self.rfile.readline(32).split(b";")[0], 16)
            if not 0 <= size <= 1_000_000 - len(body):
                return None
            body.extend(self.rfile.read(size))
            if self.rfile.read(2) != b"\r\n":
                return None
            if not size:
                return body

    @torch.inference_mode()
    def do_POST(self):
        body = self.read_body()
        if self.path != "/rerank" or not body:
            return self.send_error(400)
        payload = json.loads(body)
        docs = payload["documents"]
        if payload["model"] != "BAAI/bge-reranker-base" or not 1 <= len(docs) <= 120:
            return self.send_error(400)
        scores = []
        for i in range(0, len(docs), 12):
            batch = docs[i:i + 12]
            tokens = tokenizer([payload["query"]] * len(batch), batch, padding=True,
                               truncation=True, max_length=512, return_tensors="pt")
            scores.extend(model(**tokens.to("cuda")).logits.flatten().float().tolist())
        order = sorted(range(len(scores)), key=scores.__getitem__, reverse=True)
        results = [{"index": i, "relevance_score": scores[i]} for i in order[:payload["top_n"]]]
        body = json.dumps({"results": results}, allow_nan=False).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        print("ranked", len(docs), flush=True)


with HTTPServer(("127.0.0.1", 15439), Handler) as server:
    print("ready", flush=True)
    server.timeout = 900
    server.handle_timeout = lambda: exit(0)
    while True:
        server.handle_request()
