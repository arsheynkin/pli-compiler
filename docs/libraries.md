# HTTP, JSON, XML and sorting

Libraries and built-in functions for working with other systems and data.

## HTTP and REST (PLIHTTP)

`%INCLUDE PLIHTTP;` declares a small HTTP library for calling REST services. Like
PLIDB it comes with plic, and it uses Java's own HTTP client, so it needs nothing else.

```pli
DEMO: PROC OPTIONS(MAIN);
  %INCLUDE PLIHTTP;
  DCL S FIXED BIN(31);
  ON CONDITION(HTTPERROR) PUT SKIP LIST('failed: ' || HTTP_MSG());
  CALL HTTP_HEADER('Authorization', 'Bearer ' || TOKEN);
  S = HTTP_POST('https://api.example.com/orders', '{"item": "pen", "count": 3}');
  IF S = 201 THEN PUT SKIP LIST('created at ' || HTTP_RESPONSE_HEADER('Location'));
  S = HTTP_GET('https://api.example.com/orders?status=open');
  PUT SKIP LIST(HTTP_BODY());
END DEMO;
```

* **Requests** return the status code: `HTTP_GET(url)`, `HTTP_DELETE(url)`,
  `HTTP_POST(url, body)`, `HTTP_PUT(url, body)` and `HTTP_PATCH(url, body)`.
  `HTTP_REQUEST(method, url)` or `HTTP_REQUEST(method, url, body)` sends any other method.
  Redirects are followed.
* **HTTPS** works like HTTP. The server's certificate must be signed by an authority
  that Java trusts. For a server with a certificate of your own organization's, give Java
  a trust store that holds it, for example
  `JDK_JAVA_OPTIONS="-Djavax.net.ssl.trustStore=certs.p12 -Djavax.net.ssl.trustStorePassword=..."`.
  A certificate that isn't trusted raises `HTTPERROR` with a message that starts with
  `TLS (https) failed`.
* **The body** goes as UTF-8. Its `Content-Type` is `application/json` if it starts with
  `{` or `[`, and `text/plain` otherwise, unless a header says otherwise.
* `CALL HTTP_HEADER(name, value)` adds a header to the next request only.
  `CALL HTTP_TIMEOUT(seconds)` sets how long a request may take (at first 60 seconds).
* **The response** is kept until the next request of the same task:
  * `HTTP_BODY()` returns the body, decoded by its charset (UTF-8 if none). A body of
    more than 32767 characters, a string's limit, is read in parts with
    `HTTP_BODY(start, length)` and `HTTP_BODY_LENGTH()`, or written to a file with
    `CALL HTTP_SAVE(file)` and read from there.
  * `HTTP_RESPONSE_HEADER(name)` gives a header (case does not matter), or the null string.
  * `HTTP_STATUS()` repeats the status code.
* **Errors.** A request that fails (no connection, a time-out, a bad URL) or gets a status
  of 400 or more raises `CONDITION(HTTPERROR)`. `HTTP_MSG()` says what went wrong, for
  example `HTTP 404 Not Found (GET https://...)`.
  * If the ON-unit returns, the request returns the status, or 0 when there was no
    response. The body of an error response can still be read.
  * With no ON-unit, the error raises `ERROR` with the same message.
  * Using the library wrongly, such as a header name with a blank, raises `ERROR`.

`examples/rest.pli` asks GitHub's API about this repository and reads the reply with the
[JSON built-ins](#json). `tests/http_rest.pli`
tries each part against a small local server, `tests/java/plitest/TestServer.java`.
To read the body of a GET request as a file instead, see **Network files** under
[Supported language](language.md).

## JSON

plic has IBM's JSON built-in functions, which write JSON text from PL/I variables and read
it into them. They work on a buffer of UTF-8 text, given as a pointer and a number of bytes,
and return the number of bytes they wrote or read. So a program can build or take apart
text step by step, adding what each call returns to the pointer.

```pli
DCL 1 ORDER,
      2 ID FIXED BIN(31) INIT(1042),
      2 CUSTOMER CHAR(20) VAR INIT('Ada Lovelace'),
      2 ITEMS(2),
        3 SKU CHAR(8) VAR INIT('A-1', 'B-2'),
        3 QTY FIXED BIN(15) INIT(3, 1);
DCL BUF CHAR(1000), N FIXED BIN(31);

N = JSONPUTVALUE(ADDR(BUF), LENGTH(BUF), ORDER);
/* SUBSTR(BUF, 1, N) is now
   {"ID":1042,"CUSTOMER":"Ada Lovelace","ITEMS":[{"SKU":"A-1","QTY":3},{"SKU":"B-2","QTY":1}]} */
N = JSONGETVALUE(ADDR(BUF), N, ORDER);   /* and back */
```

* **Writing.** `JSONPUTVALUE(p, n, x)` writes the value of `x`, and `JSONPUTMEMBER(p, n, x)`
  writes `"name":value`.
  * A structure becomes an object, an array becomes an array (nested, for several
    dimensions), and an array of structures an array of objects.
  * Numbers are written as numbers, a `CHARACTER` value as a string (without the trailing
    blanks of a fixed-length one), a `BIT(1)` as `true` or `false`, and a longer `BIT`
    string as a string of `0` and `1`.
  * With `n` = 0 nothing is written, and the result is the number of bytes needed. If the
    text does not fit in `n` bytes, `ERROR` is raised.
  * `JSONPUTOBJECTSTART`, `JSONPUTOBJECTEND`, `JSONPUTARRAYSTART`, `JSONPUTARRAYEND`,
    `JSONPUTCOLON` and `JSONPUTCOMMA(p, n)` write one character, and return 1.
* **Reading.** `JSONGETVALUE(p, n, x)` reads a value into `x`, and `JSONGETMEMBER(p, n, x)`
  reads `"name":value`, whose name must be that of `x`. Without `x`, they read over the
  value or the member.
  * Names must match the structure's members, in the structure's order, but members can
    be left out. A JSON array can have fewer elements than the PL/I array; the others are
    unchanged, as is an item whose value is `null`.
  * Values are converted as an assignment converts them, so `"12"` can go into a
    `FIXED BIN` and `true` into a `BIT(1)`.
  * The `JSONGET...` functions for the punctuation return the bytes they read (blanks and
    the character), or 0 if the character is not next.
  * Invalid text, or a name that is not in the structure, raises `ERROR`, and `ONSUBCODE`
    gives the index of the byte (from 1).
* `JSONVALID(p, n)` is 0 if the bytes are one JSON value, and otherwise the index of the
  first invalid byte.
* **Names** are written in upper case. The `JSON(CASE(ASIS))` option keeps them as they
  are written in the source, and `JSON(CASE(LOWER))` writes them in lower case. Give it on a
  `*PROCESS` line at the start of the file, or as `--json=asis`. `JSONPUTVALUE` and
  `JSONPUTMEMBER` take the case as an optional fourth argument: `'LOWER'`, `'UPPER'` or
  `'ASIS'`.
  * The `JSONNAME('name')` attribute gives a member any name, such as one with a hyphen.
  * `JSONOMIT` leaves a member out of the written text when it is the null string (or blank)
    or 0.
* **`JSON(SKIP)`** (a plic extension, also `--json=skip`): the `JSONGET` functions read over
  names that are not in the structure, take names in any order, and compare them without
  regard to case. Without it, a REST reply with dozens of fields could not be read into a
  structure that names only the few a program needs.
* The text is UTF-8: `UTF8(s)` gives it from a string, and `ADDRDATA(s)` points to the text
  of a `VARYING` buffer.
* The variable cannot have `COMPLEX`, `WIDECHAR` or `GRAPHIC` items, `UNION`s, unnamed
  members, or non-computational items such as pointers.

`examples/json.pli` shows each part, and runs in the playground too.
`tests/json_ibm.pli` runs the examples of IBM's Language Reference, with the results it
gives. `tests/json_types.pli` and `tests/json_skip.pli` try the other parts.

## XML

`XMLCHAR(x, p, n)`, IBM's built-in, writes structure `x` as XML into the `n` bytes at
`p`, and returns the bytes written:

```pli
dcl 1 order,
      2 orderNr          char(20) init('1729'),
      2 customer,
        3 id     xmlattr fixed bin(31) init(2917),
        3 name   xmlattr char(32) init('jakob'),
        3 partno         fixed bin(31) init(1367),
        3 special xmlomit char(35) init('');
written = xmlchar(order, addr(buffer), stg(buffer));
/* <ORDER><ORDERNR>1729</ORDERNR><CUSTOMER ID='2917' NAME='jakob'><PARTNO>1367</PARTNO></CUSTOMER></ORDER> */
```

* Each item is an element, with its value converted to characters and trimmed. Each
  element of an array is an element of its own.
* `XMLATTR` makes an item an attribute of the structure that contains it, `XMLCONTENT`
  writes it as text without tags, and `XMLOMIT` leaves it out when it is the null string
  (or blank) or 0. `XMLNAME('name')` gives an item any name. An unnamed item (`*`) is left
  out.
* `&`, `<` and `>` are escaped, and quotes too in attributes.
* **If the buffer is too small,** it is filled and the bytes needed are returned, so
  `XMLCHAR(x, p, 0)` gives the size to allocate.
* **Names** are written in upper case. `*PROCESS XML(CASE(ASIS));` keeps them as they
  are written in the source.
* `x` must be a structure (an element, for an array of structures) of computational
  items, without `WIDECHAR` or `GRAPHIC`.
* `XMLSCRUB(p, m, q, n)` copies the `n` bytes of text at `q` into the `m` bytes at `p`,
  escaping `& < > " '`. It gives `&#xD;` for a carriage return, and a blank for other
  control characters. It returns the bytes written, the bytes needed if `p` is
  `SYSNULL()`, or -1 if the buffer is too small.

`tests/xml_ibm.pli` runs IBM's examples, with the results the Language Reference gives.

**Reading XML:** `CALL PLISAXA(e, p, x, n);` parses the `n` bytes of XML at `x`, and
`CALL PLISAXB(e, p, 'file.xml');` parses a file. As the parser reads the document, it
calls the procedures of the event structure `e`. That structure has 24 `ENTRY` members, in
IBM's order: `start_of_document`, `version_information` … `exception`. Each procedure
gets the pointer `p` first, then mostly a pointer to the text of the event inside the
document and its length:

```pli
dcl 1 events static,
      2 e01 limited entry(ptr, ptr, fixed bin(31)) returns(fixed bin(31))
            init(start_of_document),
      ...
call plisaxa(events, addr(state), addrdata(doc), length(doc));

dcl chars char(32767) based;
start_of_element: proc(token, text, len) returns(fixed bin(31));
  dcl token ptr, text ptr, len fixed bin(31);
  put skip list('element ' || substr(text->chars, 1, len));
  return(0);   /* anything else stops the parser */
end;
```

* The events and their arguments are IBM's. `&amp;` and the other four predefined
  references come as a `CHAR(1)`, character references (`&#233;`) as a number, other
  entity references as their name, and the content of an element in pieces between
  them.
* **Errors in the document** call `exception` with IBM's codes. For codes below 100
  (such as 5, end tag does not match), returning 0 continues as IBM's manual describes.
  Codes from 100 on (such as 115, the document ends inside an element) end parsing.
* The text is single-byte (ASCII or Latin-1): the code page argument and the
  encoding declaration are not checked. The parser does not validate against a DTD.
* `tests/sax_events.pli` is written the way IBM's documentation writes a SAX program:
  a package, the event table declared with `DEFINE ALIAS` and `TYPE`, and `BYVALUE`
  handlers. `tests/sax_more.pli` shows the other events and exceptions.

## Sorting (PLISRTA to PLISRTD)

IBM's interface to DFSORT is here, with the sort done in memory. The records come from
the file SORTIN or from an E15 procedure, and go to the file SORTOUT or to an E35
procedure:

| Call | Records from | Records to |
|---|---|---|
| `CALL PLISRTA(sort, record, storage, rc)` | SORTIN | SORTOUT |
| `CALL PLISRTB(sort, record, storage, rc, e15)` | E15 | SORTOUT |
| `CALL PLISRTC(sort, record, storage, rc, e35)` | SORTIN | E35 |
| `CALL PLISRTD(sort, record, storage, rc, e15, e35)` | E15 | E35 |

```pli
call plisrtd(' SORT FIELDS=(1,10,CH,A,11,4,FI,D) ', ' RECORD TYPE=F,LENGTH=(80) ',
             0, rc, getrec, putrec);
if rc ^= 0 then put skip list('the sort failed');

getrec: proc returns(char(80));          /* E15: gives the records */
  ...
  call pliretc(12);                       /* 12: here is a record; 8: there are no more */
  return(rec);
end;
putrec: proc(r);                          /* E35: takes them, in order */
  dcl r char(*);
  put skip list(r);
  call pliretc(4);                        /* 4: give the next one */
end;
```

* **The sort statement** is `SORT FIELDS=(start,length,format,A|D,...)`, or
  `FIELDS=(start,length,A|D,...),FORMAT=f`, or `FIELDS=COPY`. The formats are:
  * `CH` and `AC`: characters, compared byte by byte.
  * `BI`: unsigned binary.
  * `FI`: signed binary, as `FIXED BIN` is written in records.
  * `PD`: packed decimal (`FIXED DEC`).
  * `ZD`: zoned decimal, with the sign overpunched as `{`, `A`–`I` and `}`, `J`–`R`.
  * `FS` (or `CSF`): digits with a leading sign, as `PIC'S999'` gives.

  `SKIPREC=n` and `STOPAFT=n` are honoured, and the other options (`EQUALS`, `SIZE`,
  ...) are accepted. The sort is always stable, as with `EQUALS`.
* **The record statement** is `RECORD TYPE=F|V[,LENGTH=(n)]`.
  * `F` records are padded with blanks, or cut, to `LENGTH`, or else to the longest
    record.
  * As in DFSORT, a field of a `V` record counts the 4-byte record descriptor word,
    so its data starts at position 5, and `(1,2,BI,A)` sorts by length.
* **The files** are found as other files are: `$DD_SORTIN` and `$DD_SORTOUT`, or else
  `sortin` and `sortout`. A data set prefix (the argument after the procedures)
  replaces `SORT` in those names. `PUTENV('DD_SORTIN=data.txt')` names them from the
  program. Text files hold one record a line; for fixed-length binary records, use
  `$DD_SORTIN=/data.bin,type(fixed),recsize(80),append(n)`.
* **The return code** is 0, or 16 when the sort failed. The reason is written to
  stderr, as DFSORT writes its messages. An E15 that sets 16, or an E35 that sets 16,
  ends the sort with 16. A return code other than 8, 12 and 16 from E15, or 4 and 16
  from E35, raises `ERROR`.
* E15 may end without `RETURN` once it has called `PLIRETC(8)`, as IBM's examples do.
  The return code that the exits set is left as the program's return code, so call
  `PLIRETC` after the sort, as IBM advises.
* A record is a character string. A binary field in it must come from a record file,
  since a `CHARACTER` overlay of a structure does not hold its binary fields here.
* `tests/sort_ibm.pli` runs IBM's four examples, and `tests/sort_more.pli` the formats,
  the options and the failures.
