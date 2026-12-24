package net.yacy.scoutro.chat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import net.yacy.scoutro.chat.ChatSessions.Owner;
import net.yacy.scoutro.chat.ChatSessions.Refused;
import net.yacy.scoutro.chat.ChatSessions.Run;
import net.yacy.scoutro.chat.ChatSessions.Session;

/** The session store: ownership, order, deletion, expiry, limits and damaged files (invented conversations). */
public class ChatSessionsTest {

    private static final long DAY = 24L * 60 * 60 * 1000;
    private static final Owner ANNA = Owner.account("anna"), BERT = Owner.account("bert"), PORTAL = Owner.agent("ag_portal");

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private File dir;
    private ChatSessions store;

    private static final class Small extends ChatSessions.Limits {
        @Override
        protected int value(final String key, final int preset, final int min, final int max) {
            switch (key) {
                case SESSIONS_ACCOUNT: return 4;
                case AGENT_QUESTIONS: return 2;
                default: return preset;
            }
        }
    }

    @Before
    public void setUp() throws Exception {
        this.dir = new File(this.tmp.getRoot(), "chat");
        this.store = open();
    }

    private ChatSessions open() throws IOException {
        return new ChatSessions(this.dir, this.now::get, new Small());
    }

    private Session ask(final Owner owner, final String id, final String question, final String answer) throws Exception {
        final Run run = this.store.begin(owner, id, question);
        try {
            this.now.addAndGet(1000);
            return this.store.store(run, "local", null, answer, new JSONArray(), new JSONObject(), "[1] Text of " + question);
        } finally {
            this.store.end(run);
        }
    }

    private interface Call { void run() throws Exception; }

    private static void refused(final String reason, final Call call) throws Exception {
        try {
            call.run();
        } catch (final Refused e) {
            Assert.assertEquals(reason, e.reason);
            return;
        }
        Assert.fail("not refused: " + reason);
    }

    private String allFiles() throws IOException {
        try (Stream<Path> files = Files.walk(this.dir.toPath())) {
            final StringBuilder sb = new StringBuilder();
            for (final Path f : files.filter(Files::isRegularFile).collect(Collectors.toList())) {
                sb.append(f).append('\n').append(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
            }
            return sb.toString();
        }
    }

    @Test
    public void aConversationSurvivesARestart() throws Exception {
        final Session a = this.store.create(ANNA, "musterstadt", "");
        ask(ANNA, a.id, "Welche Bäckereien gibt es in Musterstadt?", "Zwei [1].\nZeile 2 \u2028 €");
        ask(ANNA, a.id, "Und in Neustadt?", "Keine.");
        this.store = open();
        final List<ChatSessions.Turn> turns = this.store.turns(ANNA, a.id);
        Assert.assertEquals(2, turns.size());
        Assert.assertEquals("Zwei [1].\nZeile 2 \u2028 €", turns.get(0).answer);
        Assert.assertEquals("[1] Text of Und in Neustadt?", turns.get(1).searchText);
        final Session again = this.store.get(ANNA, a.id);
        Assert.assertEquals("musterstadt", again.collection);
        Assert.assertEquals("Welche Bäckereien gibt es in Musterstadt?", again.title);
        Assert.assertEquals(2, again.turns);
        Assert.assertEquals(this.now.get(), again.updatedAt);
    }

    @Test
    public void sessionsOfOthersAreUnknown() throws Exception {
        final Session a = this.store.create(ANNA, "musterstadt", "");
        for (final Owner other : new Owner[] {BERT, PORTAL, Owner.administrators(), Owner.agent("anna")}) {
            Assert.assertTrue(this.store.list(other).isEmpty());
            refused("not_found", () -> this.store.get(other, a.id));
            refused("not_found", () -> this.store.turns(other, a.id));
            refused("not_found", () -> this.store.rename(other, a.id, "x"));
            refused("not_found", () -> this.store.delete(other, a.id));
            refused("not_found", () -> this.store.begin(other, a.id, "x"));
            refused("not_found", () -> this.store.deleteTurns(other, a.id, 1, false));
        }
        refused("not_found", () -> this.store.get(ANNA, "../chat"));
        refused("not_found", () -> this.store.get(ANNA, null));
        Assert.assertEquals(1, this.store.list(ANNA).size());
    }

    @Test
    public void theLatestSessionComesFirstAndATitleCanBeChanged() throws Exception {
        final Session a = this.store.create(ANNA, null, "");
        this.now.addAndGet(1000);
        final Session b = this.store.create(ANNA, null, "Zweite");
        Assert.assertEquals(b.id, this.store.list(ANNA).get(0).id);
        ask(ANNA, a.id, "Eine sehr lange Frage nach allen Handwerksbetrieben in Musterstadt und in der ganzen Umgebung", "Ja.");
        Assert.assertEquals(a.id, this.store.list(ANNA).get(0).id);
        Assert.assertEquals("Eine sehr lange Frage nach allen Handwerksbetrieben in…", this.store.get(ANNA, a.id).title);
        this.store.rename(ANNA, a.id, "Handwerk");
        Assert.assertEquals("Handwerk", this.store.get(ANNA, a.id).title);
        Assert.assertEquals("Handwerk", open().get(ANNA, a.id).title);
        this.store.rename(ANNA, a.id, "");
        Assert.assertTrue(this.store.get(ANNA, a.id).title.startsWith("Eine sehr"));
    }

    @Test
    public void aDeletedSessionLeavesNothingBehind() throws Exception {
        final Session a = this.store.create(ANNA, null, "");
        final Run run = this.store.begin(ANNA, a.id, "Geheimfrage");
        this.store.store(run, "no", new ChatSessions.Attachment("notiz.txt", "data:text/plain;base64,R2VoZWlt"), "Geheimantwort", null, null, null);
        this.store.end(run);
        Assert.assertEquals("data:text/plain;base64,R2VoZWlt", this.store.attachment(ANNA, a.id, 1));
        Assert.assertTrue(allFiles().contains("Geheimfrage"));
        this.store.delete(ANNA, a.id);
        Assert.assertEquals("", allFiles());
        Assert.assertEquals(0, this.dir.list().length);
        refused("not_found", () -> this.store.get(ANNA, a.id));
        refused("not_found", () -> open().get(ANNA, a.id));
    }

    @Test
    public void anAnswerOfADeletedSessionIsNotStored() throws Exception {
        final Session a = this.store.create(ANNA, null, "");
        final Run run = this.store.begin(ANNA, a.id, "Frage");
        Assert.assertFalse(run.cancelled());
        Assert.assertSame(run, this.store.running(a));
        this.store.delete(ANNA, a.id);
        Assert.assertTrue(run.cancelled());
        Assert.assertNull(this.store.store(run, "local", null, "Antwort", null, null, null));
        this.store.end(run);
        Assert.assertEquals("", allFiles());
    }

    @Test
    public void questionsCanBeDeletedOneByOneOrFromOneOn() throws Exception {
        final Session a = this.store.create(ANNA, null, "");
        for (final String q : new String[] {"eins", "zwei", "drei", "vier"}) ask(ANNA, a.id, q, "Antwort " + q);
        this.store.deleteTurns(ANNA, a.id, 1, false);
        Assert.assertEquals("zwei", this.store.get(ANNA, a.id).title);
        Assert.assertFalse(allFiles().contains("eins"));
        final Session cut = this.store.deleteTurns(ANNA, a.id, 3, true);
        Assert.assertEquals(1, cut.turns);
        Assert.assertEquals(2, open().turns(ANNA, a.id).get(0).number);
        refused("not_found", () -> this.store.deleteTurns(ANNA, a.id, 9, true));
        final Run run = this.store.begin(ANNA, a.id, "fünf");
        refused("answer_running", () -> this.store.deleteTurns(ANNA, a.id, 2, false));
        this.store.end(run);
    }

    @Test
    public void limitsOfSessionsAndAnswers() throws Exception {
        final String[] ids = new String[4];
        for (int i = 0; i < ids.length; i++) ids[i] = this.store.create(ANNA, null, "").id;
        refused("too_many_sessions", () -> this.store.create(ANNA, null, ""));
        this.store.create(BERT, null, "");
        final Run first = this.store.begin(ANNA, ids[0], "x");
        refused("answer_running", () -> this.store.begin(ANNA, ids[0], "y"));
        this.store.end(first);
        for (int i = 0; i < ChatSessions.MAX_RUNNING; i++) this.store.begin(ANNA, ids[i], "x");
        refused("too_many_answers", () -> this.store.begin(ANNA, ids[3], "x"));
        // an answer that ended long ago does not release the one written now
        this.store.end(first);
        Assert.assertNotNull(this.store.running(this.store.get(ANNA, ids[0])));
        this.store.delete(ANNA, ids[1]);
        this.store.begin(ANNA, ids[3], "x");
    }

    @Test
    public void agentsHaveADailyLimitAndTheirSessionsExpire() throws Exception {
        final Session p = this.store.create(PORTAL, "musterstadt", ""), mine = this.store.create(ANNA, null, "");
        Assert.assertEquals(p.createdAt + 30 * DAY, this.store.expiresAt(p));
        Assert.assertEquals(0L, this.store.expiresAt(mine));
        ask(PORTAL, p.id, "eins", "1");
        ask(PORTAL, p.id, "zwei", "2");
        refused("daily_limit", () -> this.store.begin(PORTAL, p.id, "drei"));
        this.now.addAndGet(DAY);
        ask(PORTAL, p.id, "drei", "3");
        this.now.addAndGet(30 * DAY - 1);
        Assert.assertEquals(1, this.store.list(PORTAL).size());
        this.now.incrementAndGet();
        refused("not_found", () -> this.store.get(PORTAL, p.id));
        Assert.assertTrue(this.store.list(PORTAL).isEmpty());
        Assert.assertFalse(allFiles().contains(p.id));
        Assert.assertEquals(1, this.store.list(ANNA).size());
    }

    @Test
    public void aRemovedIdentityLosesItsSessionsOnly() throws Exception {
        this.store.create(ANNA, null, "");
        this.store.create(ANNA, null, "");
        this.store.create(BERT, null, "");
        Assert.assertEquals(2, this.store.deleteAll(ANNA));
        Assert.assertTrue(this.store.list(ANNA).isEmpty());
        Assert.assertEquals(1, this.store.list(BERT).size());
    }

    @Test
    public void aCrashWhileWritingLosesOnlyTheLastAnswer() throws Exception {
        final Session a = this.store.create(ANNA, null, "");
        ask(ANNA, a.id, "eins", "1");
        final Path log = this.dir.toPath().resolve(a.id).resolve("session.jsonl");
        Files.write(log, "{\"n\":2,\"question\":\"zw".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        Files.createDirectory(this.dir.toPath().resolve("cs_00000000000000000000000000000000"));
        Files.createDirectory(this.dir.toPath().resolve("cs_11111111111111111111111111111111"));
        Files.write(this.dir.toPath().resolve("cs_11111111111111111111111111111111/session.jsonl"), "nothing\n".getBytes(StandardCharsets.UTF_8));
        this.store = open();
        Assert.assertEquals(1, this.store.list(ANNA).size());
        Assert.assertEquals(1, this.store.turns(ANNA, a.id).size());
        Assert.assertEquals(2, ask(ANNA, a.id, "zwei", "2").turns);
        Assert.assertEquals("zwei", open().turns(ANNA, a.id).get(1).question);
        Assert.assertFalse(new File(this.dir, "cs_00000000000000000000000000000000").exists());
        Assert.assertTrue("a damaged session is not deleted", new File(this.dir, "cs_11111111111111111111111111111111").exists());
    }

    @Test
    public void filesAreForTheServerOnly() throws Exception {
        final Session a = this.store.create(ANNA, null, "");
        final Path home = this.dir.toPath().resolve(a.id);
        Assert.assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(this.dir.toPath())));
        Assert.assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(home)));
        Assert.assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(home.resolve("session.jsonl"))));
    }
}
