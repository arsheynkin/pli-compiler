/* PLIHTTP: HTTP requests from PL/I, for REST services (%INCLUDE PLIHTTP; inside a procedure).
   A request returns the status code and keeps the response for HTTP_BODY and the others,
   until the next request of the same task. HTTP_HEADER's headers go with the next request.
   A request that fails, or gets a status of 400 or more, raises CONDITION(HTTPERROR);
   HTTP_STATUS and HTTP_MSG describe it. If the ON-unit returns, the request returns the
   status (0: no response). With no ON CONDITION(HTTPERROR) unit, it raises ERROR. */

DCL HTTPERROR CONDITION;

/* S = HTTP_GET(url), HTTP_DELETE(url) */
DCL HTTP_GET      ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.get');
DCL HTTP_DELETE   ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.delete');
/* S = HTTP_POST(url, body), HTTP_PUT(url, body), HTTP_PATCH(url, body). The body goes as
   UTF-8, as application/json if it starts with { or [, else as text/plain, unless
   HTTP_HEADER('Content-Type', ...) says otherwise */
DCL HTTP_POST     ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.post');
DCL HTTP_PUT      ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.put');
DCL HTTP_PATCH    ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.patch');
/* S = HTTP_REQUEST(method, url) or HTTP_REQUEST(method, url, body): any other method */
DCL HTTP_REQUEST  ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.request');

/* CALL HTTP_HEADER(name, value): a header for the next request */
DCL HTTP_HEADER   ENTRY OPTIONS(JAVA) EXT('pli.http.Http.header');
/* CALL HTTP_TIMEOUT(seconds): the time a request may take (at first 60) */
DCL HTTP_TIMEOUT  ENTRY OPTIONS(JAVA) EXT('pli.http.Http.timeout');

/* the last response: HTTP_BODY() whole (up to 32767 characters), or HTTP_BODY(start, length);
   HTTP_SAVE(file) writes it to a file */
DCL HTTP_BODY     ENTRY RETURNS(CHAR(32767) VAR) OPTIONS(JAVA) EXT('pli.http.Http.body');
DCL HTTP_BODY_LENGTH ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.bodyLength');
DCL HTTP_SAVE     ENTRY OPTIONS(JAVA) EXT('pli.http.Http.save');
/* a header of the last response, or the null string */
DCL HTTP_RESPONSE_HEADER ENTRY RETURNS(CHAR(4000) VAR) OPTIONS(JAVA) EXT('pli.http.Http.responseHeader');
/* the status of the last response (0: none), and what went wrong ('': nothing) */
DCL HTTP_STATUS   ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.http.Http.status');
DCL HTTP_MSG      ENTRY RETURNS(CHAR(1000) VAR) OPTIONS(JAVA) EXT('pli.http.Http.message');
