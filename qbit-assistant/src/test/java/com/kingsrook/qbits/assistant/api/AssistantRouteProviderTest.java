/*
 * Copyright 2026 Kingsrook, LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.kingsrook.qbits.assistant.api;


import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.core.type.TypeReference;
import com.kingsrook.qbits.assistant.engine.MessageParts;
import com.kingsrook.qbits.assistant.engine.TurnEvent;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantTurn;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.middleware.javalin.QJavalinMetaData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.NO_ACCESS;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.OTHER_EDITOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The routes over real HTTP (Javalin on a random port, MOCK authentication
 ** with the sessionId cookie naming the user): the contract's JSON shapes,
 ** the SSE stream (framing, seq, headers, end), replay with ?after=,
 ** cancel, feedback, and per-user isolation.
 *******************************************************************************/
class AssistantRouteProviderTest extends BaseAssistantTest
{
   private String     base;
   private HttpClient client = HttpClient.newHttpClient();



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void startServer()
   {
      QContext.clear();
      TurnStreams.setPingMillis(200);
      base = UiApiTestServer.serve(qInstance, config) + AssistantRouteProvider.BASE_PATH;
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @AfterEach
   void stopServer()
   {
      TurnStreams.setPingMillis(TurnStreams.PING_MILLIS);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private HttpResponse<String> send(String method, String path, String user, String body) throws Exception
   {
      HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path)).header("Cookie", "sessionId=" + user).timeout(Duration.ofSeconds(30));
      if(body != null)
      {
         builder.header("Content-Type", "application/json");
      }
      builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
      return (client.send(builder.build(), HttpResponse.BodyHandlers.ofString()));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static Map<String, Object> json(HttpResponse<String> response) throws Exception
   {
      return (JsonUtils.toObject(response.body(), new TypeReference<Map<String, Object>>() {}));
   }



   /*******************************************************************************
    ** A host may load its old messages after removing an optional QBit. A legacy
    ** card's compatibility verb does not make it a built-in record update.
    *******************************************************************************/
   @Test
   void removedProposalOwnerCannotReplayItsOldReview() throws Exception
   {
      int conversation = (Integer) json(send("POST", "/conversations", EDITOR, "{}")).get("id");
      int turn;
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      try
      {
         AssistantStore store = config.getRuntime().getStore();
         var prompt = store.insert(new AssistantMessage().withUserId(EDITOR).withConversationId(conversation)
            .withSeq(1).withRole("USER").withStatus("COMPLETE").withPartsJson(new MessageParts().addText("Earlier request").toJson()));
         turn = store.insert(new AssistantTurn().withUserId(EDITOR).withConversationId(conversation)
            .withUserMessageId(prompt.getId()).withStatus("COMPLETE")).getId();
         store.insert(new AssistantPendingAction().withConversationId(conversation).withTurnId(turn).withUserId(EDITOR)
            .withStatus(AssistantPendingAction.STATUS_EXECUTED).withToolName("removed_write").withSummary("Removed decision").withResultSummary("Removed result"));
         store.insert(new AssistantPendingAction().withConversationId(conversation).withTurnId(turn).withUserId(EDITOR)
            .withStatus(AssistantPendingAction.STATUS_EXECUTED).withToolName("update_record").withSummary("Registered decision"));
         Map<String, Object> old = Map.of("type", "pending_action", "actionId", 19, "summary", "Old proposal",
            "actionKind", "removed_write", "toolName", "update_record", "changes", List.of(Map.of("value", "Old private review")));
         Map<String, Object> normal = Map.of("type", "pending_action", "actionId", 20, "summary", "Existing proposal",
            "actionKind", "record_update", "toolName", "update_record", "changes", List.of(Map.of("value", "Registered review")));
         var parts = new MessageParts().addTool("old", "removed_write", "Removed label", "OK", old)
            .addTool("current", "update_record", "Current", "OK", normal);
         store.insert(new AssistantMessage().withUserId(EDITOR).withConversationId(conversation).withTurnId(turn)
            .withSeq(2).withRole("ASSISTANT").withStatus("COMPLETE").withPartsJson(parts.toJson()));
         store.insertEvent(turn, EDITOR, 1, TurnEvent.TOOL_RESULT, new TurnEvent(1, TurnEvent.TOOL_RESULT, parts.list().getFirst()).toJson());
         store.insertEvent(turn, EDITOR, 2, TurnEvent.TOOL_RESULT, new TurnEvent(2, TurnEvent.TOOL_RESULT, parts.list().getLast()).toJson());
         store.insertEvent(turn, EDITOR, 3, TurnEvent.MESSAGE_END, new TurnEvent(3, TurnEvent.MESSAGE_END, Map.of("status", "COMPLETE")).toJson());
      }
      finally
      {
         QContext.clear();
      }

      var transcript = send("GET", "/conversations/" + conversation, EDITOR, null);
      var replay = send("GET", "/turns/" + turn + "/events", EDITOR, null);
      for(var response : List.of(transcript, replay))
      {
         assertThat(response.statusCode()).isEqualTo(200);
         assertThat(response.body()).contains("Old proposal", "\"actionId\":19", "Registered review");
      }
      assertThat(List.of(transcript.body().contains("Old private review"), replay.body().contains("Old private review")))
         .as("private review in conversation and replay").containsExactly(false, false);

      provider.thenText("Here is the outcome.");
      var answer = send("POST", "/conversations/" + conversation + "/turns", EDITOR, "{\"text\":\"What happened?\"}");
      assertThat(answer.statusCode()).isEqualTo(200);
      assertThat(provider.getRequests()).hasSize(1);
      var context = new StringBuilder();
      for(var message : provider.getRequests().getFirst().getMessages())
      {
         for(ModelPart part : message.getParts())
         {
            context.append(part.getText()).append("\n");
         }
      }
      assertThat(context.toString()).contains("Earlier request", "Registered decision", "What happened?")
         .doesNotContain("Removed decision", "Removed result", "Removed label", "Old private review");
   }




   /*******************************************************************************
    ** One parsed SSE frame.
    *******************************************************************************/
   record Frame(String id, String event, Map<String, Object> data)
   {
   }



   /*******************************************************************************
    ** Read an SSE body into frames.
    *******************************************************************************/
   static List<Frame> frames(InputStream body) throws Exception
   {
      List<Frame> frames = new ArrayList<>();
      try(BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8)))
      {
         String id = null;
         String event = null;
         String data = null;
         String line;
         while((line = reader.readLine()) != null)
         {
            if(line.isEmpty())
            {
               if(event != null)
               {
                  frames.add(new Frame(id, event, JsonUtils.toObject(data, new TypeReference<Map<String, Object>>() {})));
               }
               id = event = data = null;
            }
            else if(line.startsWith("id: "))
            {
               id = line.substring(4);
            }
            else if(line.startsWith("event: "))
            {
               event = line.substring(7);
            }
            else if(line.startsWith("data: "))
            {
               data = line.substring(6);
            }
         }
      }
      return (frames);
   }



   /*******************************************************************************
    ** No usable model provider (QRun-IO/qbit-assistant#82): the probe names the
    ** server's configuration, for users with and without access, and calls
    ** answer 503 NOT_CONFIGURED instead of 403 NO_PERMISSION.
    *******************************************************************************/
   @Test
   void testNoModelProviderIsNotAPermissionProblem() throws Exception
   {
      String providerName = config.getProviderName();
      config.setProviderName("no-such-provider");
      try
      {
         for(String user : new String[] {EDITOR, NO_ACCESS})
         {
            Map<String, Object> probe = json(send("GET", "/config", user, null));
            assertThat(probe).containsEntry("enabled", false).containsEntry("reason", "NOT_CONFIGURED");
            assertThat((String) probe.get("message")).contains("No model provider").contains("Assistant > Providers").contains("ANTHROPIC_API_KEY");
         }

         HttpResponse<String> denied = send("GET", "/conversations", NO_ACCESS, null);
         assertThat(denied.statusCode()).isEqualTo(503);
         assertThat(json(denied)).containsEntry("code", "NOT_CONFIGURED");
         assertThat((String) json(denied).get("message")).contains("No model provider");

         assertThat(send("GET", "/conversations", EDITOR, null).statusCode()).isEqualTo(200);
         HttpResponse<String> turn = send("POST", "/conversations", EDITOR, "{}");
         Object id = json(turn).get("id");
         HttpResponse<String> ask = send("POST", "/conversations/" + id + "/turns", EDITOR, "{\"text\":\"hi\"}");
         assertThat(ask.statusCode()).isEqualTo(503);
         assertThat(json(ask)).containsEntry("code", "NOT_CONFIGURED");
      }
      finally
      {
         config.setProviderName(providerName);
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void testConfigProbe() throws Exception
   {
      Map<String, Object> config = json(send("GET", "/config", EDITOR, null));
      assertThat(config).containsEntry("enabled", true).containsEntry("shortcut", "mod+j").containsEntry("model", "claude-sonnet-5-5");
      assertThat((Map<String, Object>) config.get("limits")).containsEntry("maxTurnSeconds", 300).containsEntry("maxToolCallsPerTurn", 25);
      assertThat((Map<String, Object>) config.get("features")).containsEntry("writes", false);

      assertThat(json(send("GET", "/config", NO_ACCESS, null))).containsEntry("enabled", false).containsEntry("reason", "NO_PERMISSION")
         .containsEntry("message", "You do not have access to the assistant.");
      HttpResponse<String> denied = send("GET", "/conversations", NO_ACCESS, null);
      assertThat(denied.statusCode()).isEqualTo(403);
      assertThat(json(denied)).containsEntry("code", "NO_PERMISSION")
         .containsEntry("message", json(denied).get("error"))
         .containsEntry("traceId", denied.headers().firstValue("X-QQQ-Trace-Id").orElseThrow());

      setKillSwitch(true);
      assertThat(json(send("GET", "/config", EDITOR, null))).containsEntry("enabled", false).containsEntry("reason", "KILL_SWITCH");
      HttpResponse<String> blocked = send("POST", "/conversations/1/turns", EDITOR, "{\"text\":\"hi\"}");
      assertThat(blocked.statusCode()).isIn(404, 503);

      config.clear();
      this.config.setEnabled(false);
      assertThat(json(send("GET", "/config", EDITOR, null))).containsEntry("reason", "DISABLED");
      assertThat(send("GET", "/conversations", EDITOR, null).statusCode()).isEqualTo(503);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void testConversationCrudAndIsolation() throws Exception
   {
      HttpResponse<String> created = send("POST", "/conversations", EDITOR, "{\"title\":\"Posts\",\"context\":{\"tableName\":\"blog_post\",\"junk\":1}}");
      assertThat(created.statusCode()).isEqualTo(201);
      Map<String, Object> conversation = json(created);
      Integer             id           = (Integer) conversation.get("id");
      assertThat(conversation).containsEntry("title", "Posts").containsEntry("status", "ACTIVE").containsEntry("pinned", false).containsEntry("unreadCount", 0);
      assertThat(conversation).containsKeys("lastMessageAt", "createDate");

      assertThat((List<?>) json(send("GET", "/conversations", EDITOR, null)).get("conversations")).hasSize(1);
      assertThat((List<?>) json(send("GET", "/conversations", OTHER_EDITOR, null)).get("conversations")).isEmpty();

      ///////////////////////////////////////////////////////////
      // another user's conversation id: 404, never the data   //
      ///////////////////////////////////////////////////////////
      HttpResponse<String> foreign = send("GET", "/conversations/" + id, OTHER_EDITOR, null);
      assertThat(foreign.statusCode()).isEqualTo(404);
      assertThat(foreign.body()).doesNotContain("Posts");
      assertThat(json(foreign)).containsEntry("code", "NOT_FOUND")
         .containsEntry("message", json(foreign).get("error"))
         .containsEntry("traceId", foreign.headers().firstValue("X-QQQ-Trace-Id").orElseThrow());
      assertThat(send("PATCH", "/conversations/" + id, OTHER_EDITOR, "{\"title\":\"x\"}").statusCode()).isEqualTo(404);
      assertThat(send("DELETE", "/conversations/" + id, OTHER_EDITOR, null).statusCode()).isEqualTo(404);
      assertThat(send("POST", "/conversations/" + id + "/turns", OTHER_EDITOR, "{\"text\":\"hi\"}").statusCode()).isEqualTo(404);

      Map<String, Object> patched = json(send("PATCH", "/conversations/" + id, EDITOR, "{\"title\":\"Renamed\",\"pinned\":true}"));
      assertThat(patched).containsEntry("title", "Renamed").containsEntry("pinned", true);
      assertThat(send("PATCH", "/conversations/" + id, EDITOR, "{\"status\":\"GONE\"}").statusCode()).isEqualTo(400);
      assertThat(json(send("PATCH", "/conversations/" + id, EDITOR, "{\"status\":\"ARCHIVED\"}"))).containsEntry("status", "ARCHIVED");
      assertThat((List<?>) json(send("GET", "/conversations", EDITOR, null)).get("conversations")).isEmpty();
      assertThat((List<?>) json(send("GET", "/conversations?status=ARCHIVED", EDITOR, null)).get("conversations")).hasSize(1);

      Map<String, Object> loaded = json(send("GET", "/conversations/" + id, EDITOR, null));
      assertThat((Map<String, Object>) loaded.get("conversation")).containsEntry("id", id);
      assertThat((List<?>) loaded.get("messages")).isEmpty();

      ////////////////////////////////////////
      // CSRF shape and bad input refused   //
      ////////////////////////////////////////
      HttpRequest form = HttpRequest.newBuilder(URI.create(base + "/conversations")).header("Cookie", "sessionId=" + EDITOR)
         .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("title=x")).build();
      assertThat(client.send(form, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
      HttpResponse<String> invalid = send("GET", "/conversations/abc", EDITOR, null);
      assertThat(invalid.statusCode()).isEqualTo(400);
      assertThat(json(invalid)).containsEntry("code", "BAD_REQUEST")
         .containsEntry("message", json(invalid).get("error"))
         .containsEntry("traceId", invalid.headers().firstValue("X-QQQ-Trace-Id").orElseThrow());
      assertThat(send("POST", "/conversations/" + id + "/turns", EDITOR, "{}").statusCode()).isEqualTo(400);

      assertThat(send("DELETE", "/conversations/" + id, EDITOR, null).statusCode()).isEqualTo(204);
      assertThat(send("GET", "/conversations/" + id, EDITOR, null).statusCode()).isEqualTo(404);
   }



   /*******************************************************************************
    ** A resumed reader must get the same suffix even after the live stream closes.
    *******************************************************************************/
   @Test
   void replayResumesAtTheOriginalTextDelta() throws Exception
   {
      String before = "I will count the posts.";
      String after  = "There are four published posts. " + "A longer explanation. ".repeat(12);
      provider.thenToolUses(before, List.<Object[]>of(new Object[] { "count_records", input("table", "blog_post") }))
         .thenText(after);

      Integer id = (Integer) json(send("POST", "/conversations", EDITOR, "{}")).get("id");
      HttpRequest submit = HttpRequest.newBuilder(URI.create(base + "/conversations/" + id + "/turns"))
         .header("Cookie", "sessionId=" + EDITOR).header("Content-Type", "application/json")
         .POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"Count the posts.\"}")).build();
      List<Frame> live = frames(client.send(submit, HttpResponse.BodyHandlers.ofInputStream()).body()).stream()
         .filter(frame -> !"ping".equals(frame.event())).toList();
      Object turnId = live.getFirst().data().get("turnId");
      Frame result = live.stream().filter(frame -> "tool.result".equals(frame.event())).findFirst().orElseThrow();
      List<Frame> deltas = live.stream().filter(frame -> "text.delta".equals(frame.event())).toList();
      List<Frame> answer = deltas.stream().filter(frame -> Integer.parseInt(frame.id()) > Integer.parseInt(result.id())).toList();
      assertThat(answer).hasSizeGreaterThan(1);
      assertThat(deltas.stream().map(frame -> (String) frame.data().get("text")).reduce("", String::concat)).isEqualTo(before + after);

      for(String cursor : List.of(result.id(), answer.getFirst().id(), "0"))
      {
         HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/turns/" + turnId + "/events?after=" + cursor))
            .header("Cookie", "sessionId=" + EDITOR).GET().build();
         List<Frame> replay = frames(client.send(request, HttpResponse.BodyHandlers.ofInputStream()).body());
         assertThat(replay).extracting(Frame::id, Frame::event).containsExactlyElementsOf(
            live.stream().filter(frame -> Integer.parseInt(frame.id()) > Integer.parseInt(cursor))
               .map(frame -> org.assertj.core.groups.Tuple.tuple(frame.id(), frame.event())).toList());
         assertThat(replay.stream().filter(frame -> "text.delta".equals(frame.event())).toList())
            .containsExactlyElementsOf(deltas.stream().filter(frame -> Integer.parseInt(frame.id()) > Integer.parseInt(cursor)).toList());
      }
   }



   /*******************************************************************************
    ** The SSE stream end to end, then replay, feedback and the message list.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void testTurnStreamReplayAndFeedback() throws Exception
   {
      provider.thenToolUse("count_records", input("table", "blog_post", "filter", filter("AND", "status", "EQUALS", List.of("PUBLISHED"))))
         .thenText("There are **4** published posts.");

      Integer id = (Integer) json(send("POST", "/conversations", EDITOR, "{}")).get("id");

      HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/conversations/" + id + "/turns")).header("Cookie", "sessionId=" + EDITOR)
         .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"how many published posts?\",\"pageContext\":{\"tableName\":\"blog_post\"}}")).build();
      HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
      assertThat(response.headers().firstValue("Cache-Control").orElse("")).isEqualTo("no-cache");
      assertThat(response.headers().firstValue("X-Accel-Buffering").orElse("")).isEqualTo("no");

      List<Frame> frames = frames(response.body());
      List<Frame> events = frames.stream().filter(f -> !"ping".equals(f.event())).toList();
      assertThat(events.get(0).event()).isEqualTo("message.start");
      assertThat(events.get(events.size() - 1).event()).isEqualTo("message.end");
      assertThat(events.get(events.size() - 1).data()).containsEntry("status", "COMPLETE");
      for(Frame frame : events)
      {
         assertThat(frame.data().get("seq")).isEqualTo(Integer.parseInt(frame.id()));
      }
      assertThat(events).extracting(Frame::event).contains("tool.start", "tool.result", "text.delta", "usage");

      Map<String, Object> start  = events.get(0).data();
      Integer             turnId = (Integer) start.get("turnId");
      Integer             msgId  = (Integer) start.get("messageId");
      assertThat(start).containsEntry("conversationId", id).containsKey("userMessageId");

      Map<String, Object> toolResult = events.stream().filter(f -> f.event().equals("tool.result")).findFirst().orElseThrow().data();
      assertThat(toolResult).containsEntry("name", "count_records").containsEntry("outcome", "OK").containsKey("summary");
      assertThat((Map<String, Object>) toolResult.get("render")).containsEntry("type", "count").containsEntry("count", 4);

      ///////////////////////////////////
      // replay after seq 2: the rest  //
      ///////////////////////////////////
      HttpRequest replay = HttpRequest.newBuilder(URI.create(base + "/turns/" + turnId + "/events?after=2")).header("Cookie", "sessionId=" + EDITOR).GET().build();
      List<Frame> replayed = frames(client.send(replay, HttpResponse.BodyHandlers.ofInputStream()).body());
      assertThat(replayed.get(0).id()).isEqualTo("3");
      assertThat(replayed).hasSize(events.size() - 2);
      assertThat(replayed.get(replayed.size() - 1).event()).isEqualTo("message.end");
      assertThat(send("GET", "/turns/" + turnId + "/events", OTHER_EDITOR, null).statusCode()).isEqualTo(404);

      ////////////////////////////////////////////
      // the conversation re-opens as it was   //
      ////////////////////////////////////////////
      Map<String, Object>       loaded   = json(send("GET", "/conversations/" + id, EDITOR, null));
      List<Map<String, Object>> messages = (List<Map<String, Object>>) loaded.get("messages");
      assertThat(messages).hasSize(2);
      assertThat(messages.get(0)).containsEntry("role", "USER").containsEntry("status", "COMPLETE").containsEntry("turnId", turnId);
      assertThat(messages.get(1)).containsEntry("role", "ASSISTANT").containsEntry("status", "COMPLETE").containsEntry("id", msgId);
      List<Map<String, Object>> parts = (List<Map<String, Object>>) messages.get(1).get("parts");
      assertThat(parts).extracting(p -> p.get("type")).containsExactly("tool", "text");
      assertThat(parts.get(1)).containsEntry("text", "There are **4** published posts.");
      assertThat((Map<String, Object>) loaded.get("conversation")).containsEntry("title", "how many published posts?").containsEntry("unreadCount", 0);

      ////////////////
      // feedback  //
      ////////////////
      assertThat(send("POST", "/messages/" + msgId + "/feedback", EDITOR, "{\"rating\":1,\"reason\":\"accurate\"}").statusCode()).isEqualTo(204);
      assertThat(send("POST", "/messages/" + msgId + "/feedback", EDITOR, "{\"rating\":5}").statusCode()).isEqualTo(400);
      assertThat(send("POST", "/messages/" + messages.get(0).get("id") + "/feedback", EDITOR, "{\"rating\":1}").statusCode()).isEqualTo(400);
      assertThat(send("POST", "/messages/" + msgId + "/feedback", OTHER_EDITOR, "{\"rating\":-1}").statusCode()).isEqualTo(404);

      assertThat(send("POST", "/turns/" + turnId + "/cancel", EDITOR, "{}").statusCode()).isEqualTo(200);
   }



   /*******************************************************************************
    ** Cancel a running turn over HTTP; the stream ends CANCELLED; a client
    ** that disconnects does not stop the turn (it is replayable).
    *******************************************************************************/
   @Test
   void testCancelAndPings() throws Exception
   {
      provider.withDelay(Duration.ofSeconds(20)).thenText("never");
      Integer id = (Integer) json(send("POST", "/conversations", EDITOR, "{}")).get("id");

      HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/conversations/" + id + "/turns")).header("Cookie", "sessionId=" + EDITOR)
         .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"slow\"}")).build();
      var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());

      Integer turnId = null;
      long    until  = System.currentTimeMillis() + 10_000;
      while(turnId == null && System.currentTimeMillis() < until)
      {
         Thread.sleep(50);
         QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
         try
         {
            var running = new AssistantStore().listRunningTurns(EDITOR);
            turnId = running.isEmpty() ? null : running.get(0).getId();
         }
         finally
         {
            QContext.clear();
         }
      }
      assertThat(turnId).isNotNull();

      Thread.sleep(500);
      assertThat(send("POST", "/turns/" + turnId + "/cancel", OTHER_EDITOR, "{}").statusCode()).isEqualTo(404);
      HttpResponse<String> cancel = send("POST", "/turns/" + turnId + "/cancel", EDITOR, "{}");
      assertThat(cancel.statusCode()).isEqualTo(200);
      assertThat(json(cancel)).containsEntry("status", "CANCELLING");

      List<Frame> frames = frames(future.get().body());
      assertThat(frames).extracting(Frame::event).contains("ping");
      Frame end = frames.get(frames.size() - 1);
      assertThat(end.event()).isEqualTo("message.end");
      assertThat(end.data()).containsEntry("status", "CANCELLED");
   }



   /*******************************************************************************
    ** A disconnected POST keeps running; active discovery and replay can attach
    ** again while the answer is blocked, then receive the terminal frame.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void testDisconnectRefreshAndReattach() throws Exception
   {
      CountDownLatch entered = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      provider.thenToolUses("I am checking the count before answering. ", List.<Object[]>of(new Object[] { "count_records", Map.of("table", "blog_post") }))
         .thenRespond(request ->
         {
            entered.countDown();
            try
            {
               if(!release.await(5, TimeUnit.SECONDS))
               {
                  throw (new IllegalStateException("test did not release provider"));
               }
            }
            catch(InterruptedException e)
            {
               Thread.currentThread().interrupt();
            }
            return (new ModelResponse().withParts(List.of(ModelPart.text("Finished after reconnect."))).withStopReason(ModelResponse.STOP_END_TURN));
         });
      Integer conversation = (Integer) json(send("POST", "/conversations", EDITOR, "{}")).get("id");
      HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/conversations/" + conversation + "/turns"))
         .header("Cookie", "sessionId=" + EDITOR).header("Content-Type", "application/json")
         .POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"count posts\"}")).build();
      int lastSeq = 0;
      try
      {
         HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
         assertThat(response.statusCode()).isEqualTo(200);
         try(BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8)))
         {
            String event = null;
            String line;
            while((line = reader.readLine()) != null)
            {
               if(line.startsWith("id: "))
               {
                  lastSeq = Integer.parseInt(line.substring(4));
               }
               if(line.startsWith("event: "))
               {
                  event = line.substring(7);
               }
               if(line.isEmpty() && "text.delta".equals(event))
               {
                  break;
               }
            }
         }
         assertThat(lastSeq).isPositive();
         assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
         HttpResponse<String> activeResponse = send("GET", "/turns/active", EDITOR, null);
         assertThat(activeResponse.statusCode()).isEqualTo(200);
         List<Map<String, Object>> active = (List<Map<String, Object>>) json(activeResponse).get("turns");
         assertThat(active).hasSize(1);
         Map<String, Object> turn = active.getFirst();
         assertThat(turn).containsEntry("live", true).containsEntry("phase", "thinking").containsEntry("conversationId", conversation)
            .containsKeys("startedAt", "heartbeatAt", "elapsedMs", "concurrencyMode");
         assertThat(json(send("GET", "/turns/active", OTHER_EDITOR, null)).get("turns")).isEqualTo(List.of());
         assertThat(send("GET", "/turns/active", NO_ACCESS, null).statusCode()).isEqualTo(403);
         HttpRequest attach = HttpRequest.newBuilder(URI.create(base + "/turns/" + turn.get("turnId") + "/events?after=0"))
            .header("Cookie", "sessionId=" + EDITOR).GET().build();
         HttpResponse<InputStream> attached = client.send(attach, HttpResponse.BodyHandlers.ofInputStream());
         release.countDown();
         List<Frame> followed = frames(attached.body());
         assertThat(followed.getFirst().event()).isEqualTo("message.start");
         assertThat(followed.getFirst().data()).containsKey("startedAt");
         assertThat(followed.getLast().event()).isEqualTo("message.end");
         assertThat(followed.getLast().data()).containsEntry("status", "COMPLETE");
         HttpRequest replay = HttpRequest.newBuilder(URI.create(base + "/turns/" + turn.get("turnId") + "/events?after=" + lastSeq))
            .header("Cookie", "sessionId=" + EDITOR).GET().build();
         List<Frame> rest = frames(client.send(replay, HttpResponse.BodyHandlers.ofInputStream()).body());
         assertThat(Integer.parseInt(rest.getFirst().id())).isEqualTo(lastSeq + 1);
         assertThat(rest.getLast().event()).isEqualTo("message.end");
      }
      finally
      {
         release.countDown();
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   void testDeriveTitle()
   {
      assertThat(AssistantApi.deriveTitle("  how many posts?\nmore lines")).isEqualTo("how many posts?");
      String title = AssistantApi.deriveTitle("find every published blog post that is missing a meta description and an excerpt please");
      assertThat(title).endsWith("…").hasSizeLessThanOrEqualTo(AssistantApi.TITLE_MAX_CHARS);
      assertThat(AssistantApi.deriveTitle("x".repeat(100))).hasSize(AssistantApi.TITLE_MAX_CHARS);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   void testRegistration()
   {
      AssistantRoutes.register(qInstance);
      AssistantRoutes.register(qInstance);
      List<QCodeReference> references = QJavalinMetaData.of(qInstance).getAdditionalRouteProviderReferences();
      assertThat(references).filteredOn(r -> r.getName().equals(AssistantRouteProvider.class.getName())).hasSize(1);
   }



   /*******************************************************************************
    ** Insert / update the policy row (as an admin).
    *******************************************************************************/
   private void setKillSwitch(boolean on) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.ADMIN));
      try
      {
         AssistantStore  store  = new AssistantStore();
         AssistantPolicy policy = store.loadPolicy();
         if(policy == null)
         {
            store.insert(new AssistantPolicy().withName("default").withKillSwitch(on).withKillSwitchReason("Maintenance."));
         }
         else
         {
            store.update(policy.withKillSwitch(on));
         }
         config.getRuntime().getPolicyService().invalidate();
      }
      finally
      {
         QContext.clear();
      }
   }

}
