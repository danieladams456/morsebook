"""Fetch public OPFs in serial batches using the maintainer's gh login."""

import json
import subprocess
import time


def repository(slug):
    return slug.replace("/", "_")[:100]


def query_for(slugs):
    fields = []
    for i, slug in enumerate(slugs):
        name = repository(slug)
        fields.append(f'b{i}: repository(owner:"standardebooks", name:"{name}") {{'
                      'object(expression:"HEAD:src/epub/content.opf") { ... on Blob { text isTruncated } } }')
    return 'query { rateLimit { remaining resetAt } ' + ' '.join(fields) + ' }'


def request(query):
    result = subprocess.run(
        ["gh", "api", "graphql", "--include", "--input", "-"],
        input=json.dumps({"query": query}), text=True, capture_output=True, timeout=90,
    )
    head, _, body = result.stdout.partition("\n\n")
    if not head.startswith("HTTP/"):
        raise RuntimeError(result.stderr.strip() or "No HTTP response from gh")
    headers = {}
    for line in head.splitlines()[1:]:
        key, _, value = line.partition(":")
        headers[key.lower()] = value.strip()
    status = int(head.split()[1])
    # A proxy may return an HTML error page instead of GraphQL JSON.
    if status >= 500 or status == 429:
        return status, headers, {}
    return status, headers, json.loads(body)


def fetch(slugs):
    query = query_for(slugs)
    for attempt in range(4):
        status, headers, response = request(query)
        errors = response.get("errors") or []
        messages = [error["message"] for error in errors] or [response.get("message", "")]
        limited = (status == 429 or (status == 403 and headers.get("x-ratelimit-remaining") == "0") or "retry-after" in headers
                   or any("rate limit" in m.lower() for m in messages)
                   or any(e.get("type") == "RATE_LIMITED" for e in errors))
        if not limited and status < 500:
            if status != 200 or errors:
                raise RuntimeError(f"GitHub HTTP {status}: {messages}")
            data = response["data"]
            for i, slug in enumerate(slugs):
                blob = (data[f"b{i}"] or {}).get("object")
                if not blob or blob["isTruncated"] or not blob["text"]:
                    raise ValueError(f"Missing or truncated OPF for {slug}")
                yield slug, blob["text"].encode()
            if data["rateLimit"]["remaining"] == 0:
                raise RuntimeError(f"GitHub quota exhausted. Resume after {data['rateLimit']['resetAt']}")
            return
        if attempt == 3:
            raise RuntimeError(f"GitHub HTTP {status}: {messages}")
        wait = max(int(headers.get("retry-after", 0)), (60 if limited else 5) * 2**attempt)
        if headers.get("x-ratelimit-remaining") == "0" and "x-ratelimit-reset" in headers:
            wait = max(wait, int(headers["x-ratelimit-reset"]) - int(time.time()) + 1)
        print(f"GitHub HTTP {status}, waiting {wait}s before retry", flush=True)
        time.sleep(wait)
