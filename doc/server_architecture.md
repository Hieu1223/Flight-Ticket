## Overview

Handler:
```CPP
Handler<T>(const RequestReader*, ResponseWriter*, Session*)
```

ResponseWriter:
    writeResponse //send back normal response
    doACK //send back empty response
    writeEvent //send back response with code field ommited

Server:
Protocol Layer
Request -> Json Parser -> Create RequestReader and Response Writer object -> create session -> Mux (using type) to get handler function pointer -> Spawn a coroutine
Session (a mapping sessionId -> SessionObject, also contain a lock to handle concurrency)
