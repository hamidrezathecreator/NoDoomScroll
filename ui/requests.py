"""Ordered background requests with results dispatched to the UI thread."""
from dataclasses import dataclass
from queue import Full, Queue
from threading import Thread
import time


@dataclass(eq=False)
class Request:
    key: object
    work: object
    done: object
    label: str
    submitted: float
    started: object = None


class RequestQueue:
    def __init__(self, dispatch, clock=time.monotonic):
        self.dispatch = dispatch
        self.clock = clock
        self.pending = set()
        self.outstanding = []
        self.jobs = Queue(maxsize=32)
        Thread(target=self._run, name="NoDoomScroll-requests", daemon=True).start()

    def submit(self, key, work, done, label="state"):
        if key is not None and key in self.pending:
            return False
        if len(self.outstanding) >= 32:
            raise Full
        request = Request(key, work, done, label, self.clock())
        self.jobs.put_nowait(request)
        self.outstanding.append(request)
        if key is not None:
            self.pending.add(key)
        return True

    def status(self):
        now = self.clock()
        return dict(pending=len(self.outstanding),
                    saving=any(request.label not in ("state", "health", "apps", "stats", "diagnostics")
                               for request in self.outstanding),
                    slow=any(now - request.submitted >= 10 for request in self.outstanding))

    def _run(self):
        while True:
            request = self.jobs.get()
            request.started = self.clock()
            try:
                result, error = request.work(), None
            except Exception as failure:
                result, error = None, failure
            self.dispatch(lambda request=request, result=result, error=error:
                          self._complete(request, result, error))
            self.jobs.task_done()

    def _complete(self, request, result, error):
        if request.key is not None:
            self.pending.discard(request.key)
        self.outstanding.remove(request)
        request.done(result, error)
