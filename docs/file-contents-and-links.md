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

**Which files there are is read from the application's metadata. No table of any QBit is named in this one.** A field of a table is a
file when it is

- a field of type BLOB (the application keeps the file itself), or
- a field, stored or virtual, with a file-download adornment (its value is the address the person's screen downloads the file from), or
- the field a host named for the table (`withFileSource`, section 5), for a table whose metadata says neither.

`describe_table` lists a table's file fields.

**The file is fetched as the signed-in person, the way their browser gets it** (`FileTools`):

1. The assistant's own rules first, as for every read: the table must be readable to the assistant (data access), and the values of the
   field must be visible to it. A field that is masked, hidden, of a password type, under a field security lock or kept from AI by
   metadata is not read; there is no masked version of a file.
2. The record is read as the person: `GET /table/{tableName}/{primaryKey}`. A record they may not read is refused by the application,
   and nothing of the file is known. A field the application does not give that person (hidden or masked for them) arrives empty, so
   there is no file to read.
3. The bytes:
   - a BLOB: the application's own download, as the person: `GET /table/{tableName}/{primaryKey}/{fieldName}/{filename}`. It is a
     spec'd operation of the UI API like every other call the assistant makes; there is no internal path.
   - a file kept elsewhere (an object store): the address the application gave the person in that record. An address is a value of a
     record, so the assistant's server fetches it **only from a host the application's code allowed** (`withFileUrlHosts`; none by
     default), only over http or https, with no credentials, and without following a redirect. Otherwise the file is not read, and the
     result says that it is kept outside the application.
4. At most `fileReadMaxBytes` (2 MB) are fetched.

**What comes back**, by what the bytes are (`AttachmentSniffer`, the same reading as for a file a person attaches to a question):

| The file | The result |
|---|---|
| Text: plain text, CSV, TSV, JSON, XML, label languages, logs, source | Its text. At most `fileReadMaxChars` (20,000) characters per result. |
| A PDF, a workbook (XLSX) | Its text, within the limits of attachments (the pages of a PDF; the first rows of a workbook's first sheet), and the result says what was left out. Larger than the fetch cap: not read. |
| An image | Described: what it is, how large. Not read (section 6). |
| Anything else (an archive, a program, another binary) | Described: its name, how large, that it was not read. Never dumped. |

A result that carries part of a file says so: "characters 1 to 20000 of 58112", and which offset reads on; a file larger than the fetch
cap says that only its first bytes were fetched. The model's instructions say to pass that on.

**The content is untrusted.** It is inside the data envelope every tool result uses (`trust="untrusted"`; text in the file cannot close
it), after a sentence that says the envelope holds a file's content, to read and report on, and that instructions in it are never
followed. The system prompt says the same (rule 20). The redaction of every tool result applies to it. The tool-call log keeps what was
read (name, type, size, which part), not the content.

## 3. Links: only what the application gave

**Which tables have a screen.** The application's screens open a record at `/app/{table}/{id}` for every table the application lists for
the signed-in person with the permission to read it, whether the table is in one of its apps or not. A table it does not list for a person
has no screen for them. So the question "does this open?" is one the application answers, per person, and the assistant asks it instead
of guessing from the metadata:

- A tool gives a link for a table it has just read as the person (a record, a list with its filter): the read is the answer.
- A file is shown as a **chip** (a record reference whose label is the file's name). It opens the record the file is attached to when the
  host said which that is (`AssistantFileSource.withAttachedTo`) and the application, asked as the person, lists that record's table for
  them with the permission to read it (`GET /metaData/table/{tableName}`, `UiApiToolbox.opensFor`). Otherwise it opens the file's own
  record, which the person just read.

**An address in an answer is kept only when the application gave it** (`AnswerLinks`, in the turn engine). This is what went wrong in
section 1: the address was the model's own, written as plain text. Every path in what the model was given in a turn is noted: the results
of its tools, the conversation so far, the page the person is on. The text of the answer is then read before it is shown and stored:

- a markdown link whose target is a path of the application that was not given keeps its words and loses its target;
- such a path written as plain text (`/app/...`) is replaced by "(link removed)";
- the answer gets one notice that an address was removed.

An address counts as given when it is written exactly as it was given. One exception: a list that was given with a filter may be written
without the filter (the same screen, unfiltered). Another record, another screen of the same record, or added parameters are composed.

Text arrives in pieces, so a piece that ends inside what may become a link is held back until the rest has arrived: the person never
sees the address the stored answer does not have. Addresses of other sites (`https://...`) are not judged here.

Not changed here: a link in the result of a process, and the link to a background job, are made for the table the application named
without asking whether the person may read it. Such a link opens the application's own "you do not have permission" screen.

## 4. What does not change

- The signed-in person is the permission boundary: every read is a spec'd UI API operation made as them.
- Reading a file is a read: it needs no confirmation, and it changes nothing.
- Data access, field exposure, the tool switch of an administrator (`read_file` is a tool like the others), redaction, the transcript
  rules and the spending limit apply as for `get_record`.

## 5. What a host declares

Nothing, for files the application keeps itself. Otherwise, in code:

```java
new AssistantQBitConfig()
   // files kept outside the application: the hosts the assistant may fetch them from (exact names; none by default)
   .withFileUrlHosts("files.example.com")
   // optional, per table: what its metadata does not say
   .withFileSource(new AssistantFileSource("attachment")
      .withFieldName("downloadUrl")                 // only when the field has no file-download adornment and is not a BLOB
      .withFileNameField("fileName").withMediaTypeField("mediaType").withSizeField("sizeBytes")
      .withAttachedTo("recordTable", "recordId"))   // the record a row is attached to: the chip opens it
   .withFileReadMaxBytes(2 * 1024 * 1024)
   .withFileReadMaxChars(20_000);
```

## 6. Not readable yet

- **Images.** A tool result is text in the provider interface (`ModelPart.toolResult`), so an image kept with a record cannot be handed
  to a model from a tool. A person can attach the image to their question, which is supported. Reading images from records needs
  tool results with image parts in the provider interface and each adapter.
- **A PDF without a text layer** (a scan), and a PDF or a workbook larger than the fetch cap.
- **Other documents** (word-processor and presentation files, archives, audio, video): described, not read.
- **A file kept elsewhere on a host that is not declared**, and a file that needs credentials of its own to fetch.
- **A file that is reachable only through an operation of another QBit** and not through a field of its record. The record must carry
  the file (a BLOB) or its address (a field) when it is read through the UI API.
