"""Offline GPU worker. Input: [content hash, contextualized text]; output: [hash, unit CLS]."""
import json
import sys
import time

import torch
import torch.nn.functional as F
from tokenizers import Tokenizer
from transformers import BertModel

sys.stdin.reconfigure(encoding="utf-8")
path = sys.argv[1]
tok = Tokenizer.from_file(path + "/tokenizer.json")
tok.enable_truncation(max_length=512)
tok.enable_padding(pad_to_multiple_of=8)
model = BertModel.from_pretrained(path, local_files_only=True, weights_only=True)
model = model.to(device="cuda", dtype=torch.float16).eval()


@torch.inference_mode()
def encode(rows):
    batch = tok.encode_batch([r[1] for r in rows])
    ids = torch.tensor([r.ids for r in batch], device="cuda")
    mask = torch.tensor([r.attention_mask for r in batch], device="cuda")
    vectors = model(input_ids=ids, attention_mask=mask).last_hidden_state[:, 0]
    vectors = F.normalize(vectors.float(), dim=1).cpu().tolist()
    for (key, _), vector in zip(rows, vectors, strict=True):
        print(json.dumps([key, vector], allow_nan=False, separators=(",", ":")))
    sys.stdout.flush()


started = time.monotonic()
batch = []
count = 0
for line in sys.stdin:
    batch.append(json.loads(line))
    if len(batch) == 32:
        encode(batch)
        count += len(batch)
        batch.clear()
        if count == 32 or count % 1024 == 0:
            print(f"{count} documents in {time.monotonic() - started:.1f}s", file=sys.stderr)
if batch:
    encode(batch)
