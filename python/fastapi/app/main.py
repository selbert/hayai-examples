"""Demo endpoints proxying to Hayai. No auth of their own: local example
only, anyone who can reach them can spend your Hayai quota."""
from fastapi import FastAPI, Query, Request
from fastapi.responses import Response

from .hayai_client import HayaiClient, HayaiError, HayaiSettings

app = FastAPI(title="Hayai example client - FastAPI")
hayai = HayaiClient(HayaiSettings.from_env())


def passthrough(upstream) -> Response:
    # Status, body and diagnostics reach the caller unchanged: a 422 is
    # information, not a generic failure.
    return Response(content=upstream.content, status_code=upstream.status_code,
                    media_type=upstream.headers.get("content-type"))


@app.exception_handler(HayaiError)
async def hayai_error(_request: Request, exc: HayaiError) -> Response:
    return Response(content=exc.body, status_code=exc.status,
                    media_type="application/json")


@app.get("/example/formats")
async def formats():
    return passthrough(await hayai.formats())


@app.post("/example/detect")
async def detect(request: Request):
    return passthrough(await hayai.detect(await request.body()))


@app.post("/example/validate")
async def validate(request: Request):
    return passthrough(await hayai.validate(await request.body()))


@app.post("/example/parse")
async def parse(request: Request):
    return passthrough(await hayai.parse(await request.body()))


@app.post("/example/preflight")
async def preflight(request: Request, targetFormat: str = Query(...)):
    return passthrough(await hayai.preflight(await request.body(), targetFormat))


@app.post("/example/convert")
async def convert(request: Request, targetFormat: str = Query(...),
                  failOnValidationError: bool = Query(True)):
    return passthrough(await hayai.convert_detailed(
        await request.body(), targetFormat, failOnValidationError))
