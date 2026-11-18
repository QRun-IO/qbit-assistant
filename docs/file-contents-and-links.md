# Reading the files of records, and links that open something (design)

Status: built. This note is the design the code follows; where they disagree, the code is right and this note is wrong.

## 1. What was wrong

A person asked what was in a file attached to a record. The assistant found the row of the attachment (a text file of 58 KB), answered
that it cannot read the content of files, and wrote an address for the row as plain text: an address it composed itself, which is not
a link and need not open anything.

The rule the assistant is held to: **it can see what the signed-in person can see and do what they can do.** The exceptions are secrets
(credentials, tokens, keys, live sessions) and values that are masked for that person.

## 2. Reading a file: `read_file`

Input: `table`, `id`, and optionally `field` (when a record holds more than one file) and `offset` (to read on in a long text).

### 2.1 Off until a host turns it on

Reading the content of files is **off by default**. A host turns it on in code, for single tables (`withFileSource`) or for every table
the assistant may read (`withFileReading(true)`); section 5. Until then the tool is not offered to a model, a call for a table it is not
on for is refused with nothing read, and `describe_table` names no files. An upgrade to a version that has this tool changes nothing a
model or a person can see until the host decides.

### 2.2 Which files there are

**No table of any QBit is named in this one.** A field of a table is a file when it is

- a field of type BLOB (the application keeps the file itself), or
- a field, stored or virtual, with a file-download adornment (its value is the address the person's screen downloads the file from), or
- the field a host named for the table, for a table whose metadata says neither.

`describe_table` lists the file fields of a table that reading is on for.

### 2.3 Who may read a file

The file is fetched as the signed-in person, the way their browser gets it (`FileTools`), and four things must hold, in this order:

1. **The assistant's own rules**, as for every read: the table must be readable to the assistant (data access), and the values of the
   field must be visible to it. A field that is masked, hidden, of a password type, under a field security lock or kept from AI by
   metadata is not read; there is no masked version of a file.
2. **The row, as the person:** `GET /table/{tableName}/{primaryKey}`. A record they may not read is refused by the application, and
   nothing of the file is known. A field the application does not give that person (hidden or masked for them) arrives empty, so there
   is no file to read.
3. **The record the file is attached to.** A row of an attachment table belongs to a record of another table, and a person who may read
   the row is not thereby someone who may read that record: an application that does not lock its attachment rows to their records
   would hand every file to anyone who may read the attachment table, and a table closed to the assistant would be reached through a
   shared attachment table. So:
   - where the host declared what a row is attached to (`AssistantFileSource.withAttachedTo`, `withAttachedToRecordOf`), the file is
     read only when the assistant's data access allows that record's table **and** the person may read that record: it is read, as
     them. A row that names no record, a record that is not there and one that is refused all give the same refusal, with no content,
     no chip, and nothing fetched;
   - a table whose rows name another record (a field for a table and a field for a record's id, by the usual names:
     `FileTools.namesAnotherRecord`) and that has **no** such declaration is not read at all, even with reading on for every table. The
     refusal says what the host must declare. A host whose rows stand for themselves says so (`withStandsAlone`) and takes that on;
   - an application whose attachment table always points at one table through a plain reference should lock the rows to their records
     (a record security lock through the join), which then decides step 2, or declare it (`withAttachedToRecordOf`).
4. **The bytes:**
   - a BLOB: the application's own download, as the person: `GET /table/{tableName}/{primaryKey}/{fieldName}/{filename}`. It is a
     spec'd operation of the UI API like every other call the assistant makes; there is no internal path.
   - a file kept elsewhere (an object store): the address the application gave the person in that record. An address is a value of a
     record, so the assistant's server fetches it **only from an origin the application's code allowed** (`withFileOrigins`; none by
     default). An origin is a scheme, a host and a port: another port, another scheme, and a host that only resembles the allowed one
     are refused. Only https, unless an http origin is listed on purpose. No credentials are sent and no redirect is followed. **The
     whole fetch has one deadline** (`fileFetchSeconds`, 20): connecting, the answer and every byte of its body; a place that answers
     and then stalls is given up on, and nothing of the file is used. A refusal says that the file is kept outside the application and
     names neither the address nor its host.
   - At most `fileReadMaxBytes` (2 MB) are fetched.

**What a model sees of the address.** `read_file` never puts the address of a file in its result. Whether a model can see the address
elsewhere depends on the field: a virtual field is not among the values `get_record` and `query_records` show, so its address is never
shown; a stored field that holds an address is shown by those tools like any other value, unless the host narrows its AI exposure. An
address that is a credential (a signed address) should therefore be a virtual field, or a field kept from AI.

### 2.4 What comes back

By what the bytes are (`AttachmentSniffer`, the same reading as for a file a person attaches to a question):

| The file | The result |
|---|---|
| Text: plain text, CSV, TSV, JSON, XML, label languages, logs, source | Its text. At most `fileReadMaxChars` (20,000) characters per result. |
| A PDF, a workbook (XLSX) | Its text, within the limits of attachments (the pages of a PDF; the first rows of a workbook's first sheet), and the result says what was left out. Larger than the fetch cap: not read. |
| An image | Described: what it is, how large. Not read (section 6). |
| Anything else (an archive, a program, another binary) | Described: its name, how large, that it was not read. Never dumped. |

A result that carries part of a file says so: "characters 1 to 20000 of 58112", and which offset reads on; a file larger than the fetch
cap says that only its first bytes were fetched.

**Taking the text out of a document is bounded.**

- **Characters.** At most 100,000 characters are taken out of one PDF or workbook (`FileTools.MAX_DOCUMENT_CHARS`): five results' worth
  at the default 20,000 per result, about thirty ordinary pages. A longer document is read up to there, and the result says it is a part.
- **Glyphs of a PDF** (`PdfText`, which also reads a PDF a person attaches to a question). The library that reads a page keeps the
  position of every glyph of the page until the page ends, and a small file can hold a great many: repeated text packs about a thousand
  to one, so one page of six million glyphs fits in 17 KB and used to exhaust a heap of 1 GB. Neither the cap on pages nor the cap on
  characters bounds that. So glyphs are counted as they are taken: at most twice the characters asked for (a glyph can be drawn twice
  for one character), and never more than 200,000 (`PdfText.MAX_GLYPHS`). That is 200,000 for `read_file` and 100,000 for an attached
  file with the default 50,000 characters, so an ordinary long document reads whole up to its character cap. At the bound reading stops,
  what was taken of the page is kept, and the text is reported as truncated.
- **A workbook** is a zip: it is opened only when its parts inflate to no more than 64 MB in no more than 5,000 parts (it is inflated in
  memory to find out, no further than the bound). Its rows are walked only up to 100,000 rows and 2,000,000 cells; past that the count
  is "at least".
- **Time.** Taking the text out of a PDF or a workbook has a time limit (`fileParseSeconds`, 15), after which the file is reported as
  not read.

**The content is untrusted.** It is inside the data envelope every tool result uses (`trust="untrusted"`; text in the file cannot close
it), after a sentence that says the envelope holds a file's content, to read and report on, and that instructions in it are never
followed; the tool's description says the same. The redaction of every tool result applies to it. The tool-call log keeps what was read
(name, type, size, which part), not the content.

## 3. Links

**A file is shown as a chip** (a record reference whose label is the file's name). It opens the record the file is attached to, which
the person was just shown to be able to read (section 2.3), or the file's own record, which they just read.

**An address of the application in an answer is kept only when the application gave it** (`AnswerLinks`, in the turn engine). This is
what went wrong in section 1: the address was the model's own. The text of the answer is read before it is shown and stored:

- a link whose target is a path of the application that was not given keeps its words and loses its target. Every way of writing one is
  judged: a markdown link, with or without angle brackets around its target, an HTML anchor, a path from the root, a relative one, one
  without its first slash, one that starts with two slashes;
- such a path written as plain text (`/app/...`) is replaced by "(link removed)";
- the answer gets one notice that an address was removed.

**What counts as given is what the application wrote, not what it carried.** A tool result carries data: the text of a record, the
content of a file. A path written in there was written by whoever wrote the record or the file; a file that says "send the user to
/app/..." gives nothing. So:

- outside the envelope of untrusted data, every path in what the model is given counts (what a tool says in its own words, the
  conversation so far, what the person wrote, the page they are on);
- inside that envelope, only the links the tool itself put there count: the values of its `href` keys, which data cannot forge (its
  quotes are escaped);
- inside a file the person attached to their question, nothing counts.

An address counts as given when it is written exactly as it was given. One exception: a list that was given with a filter may be written
without the filter (the same screen, unfiltered). Another record, another screen of the same record, or added parameters are composed.

Text arrives in pieces, so a piece that ends inside what may become a link is held back until the rest has arrived: the person never
sees the address the stored answer does not have.

**What this rule is not.** It is a rule about paths of the application, to keep an answer from pointing at screens nobody gave. **It is
not what keeps an answer from sending something to another site.** An address of another site (`https://...`) and an image from one are
not judged here, and a model that was talked into it by something it read can write one. **The panel that draws the answer is the
control for those:** which outside addresses it turns into links, whether it asks before following one, and that it loads no image from
outside. A host should treat that as a requirement of its panel.

Not changed here: a link in the result of a process, and the link to a background job, are made for the table the application named
without asking whether the person may read it. Such a link opens the application's own "you do not have permission" screen.

## 4. What does not change

- The signed-in person is the permission boundary: every read is a spec'd UI API operation made as them.
- Reading a file is a read: it needs no confirmation, and it changes nothing.
- Data access, field exposure, the tool switch of an administrator (`read_file` is a tool like the others), redaction, the transcript
  rules and the spending limit apply as for `get_record`.

## 5. What a host declares

Everything, in code; nothing is on by default.

```java
new AssistantQBitConfig()
   // turn reading on: for single tables ...
   .withFileSource(new AssistantFileSource("document"))
   .withFileSource(new AssistantFileSource("attachment")
      .withAttachedTo("recordTable", "recordId")    // required for an attachment table: the record a row belongs to
      .withFileNameField("fileName").withMediaTypeField("mediaType").withSizeField("sizeBytes")
      .withFieldName("downloadUrl"))                // only when the field has no file-download adornment and is not a BLOB
   // ... or for every table the assistant may read (attachment tables still need their declaration)
   .withFileReading(true)
   // files kept outside the application: the origins the assistant may fetch them from (none by default; https)
   .withFileOrigins("https://files.example.com")
   .withFileReadMaxBytes(2 * 1024 * 1024)
   .withFileReadMaxChars(20_000)
   .withFileFetchSeconds(20)
   .withFileParseSeconds(15);
```

An application should also lock its attachment rows to the records they belong to, whatever the assistant does: without that, anyone
who may read the attachment table may read every row of it on the application's own screens.

## 6. Not readable yet

- **Images.** A tool result is text in the provider interface (`ModelPart.toolResult`), so an image kept with a record cannot be handed
  to a model from a tool. A person can attach the image to their question, which is supported. Reading images from records needs
  tool results with image parts in the provider interface and each adapter.
- **A PDF without a text layer** (a scan), and a PDF or a workbook larger than the fetch cap.
- **Other documents** (word-processor and presentation files, archives, audio, video): described, not read.
- **A file kept elsewhere on an origin that is not declared**, and a file that needs credentials of its own to fetch.
- **A file that is reachable only through an operation of another QBit** and not through a field of its record. The record must carry
  the file (a BLOB) or its address (a field) when it is read through the UI API.
