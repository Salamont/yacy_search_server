/*
 *  ChatSessions
 *  Copyright 2026 by Scoutro contributors
 *  Scoutro is an independent community project based on YaCy.
 *
 *  This library is free software; you can redistribute it and/or
 *  modify it under the terms of the GNU General Public License
 *  as published by the Free Software Foundation; either version 2
 *  of the License, or (at your option) any later version.
 *
 *  This library is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *  General Public License for more details.
 */

package net.yacy.scoutro.chat;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import net.yacy.cora.util.ConcurrentLog;
import net.yacy.search.Switchboard;

/**
 * The chat sessions of this Scoutro instance: conversations kept on the
 * server until their owner deletes them (docs/SCOUTRO_CHAT_SESSIONS.md).
 * <p>
 * A session belongs to exactly one {@link Owner} (an account, the
 * administrators without an account, or an agent) and searches one collection
 * for its whole life. Every method takes the owner; a foreign and an unknown
 * session are the same to it, so ids are no oracle.
 * <p>
 * Each session is one directory below {@value #RELATIVE_DIR} with owner-only
 * permissions: {@value #LOG_FILE} (one JSON line for the session, then one per
 * question with its answer) and one file per attachment. Deleting a session
 * removes its directory. Files instead of a table in a database: SQLite's temp
 * directory is process-wide and belongs to the knowledge graph
 * (net.yacy.scoutro.knowledge.store), and a deleted file leaves no pages
 * behind in a shared one.
 * <p>
 * A question is stored together with its answer, when the answer is complete.
 * While it is written the session has a {@link Run}; deleting the session
 * cancels it, and its answer is not stored.
 */
public final class ChatSessions {

    private static final ConcurrentLog LOG = new ConcurrentLog("SCOUTRO-CHAT");

    /** Relative to the YaCy data root (the parent of DATA). */
    public static final String RELATIVE_DIR = "DATA/SCOUTRO/chat";
    static final String LOG_FILE = "session.jsonl";
    private static final String ATTACHMENT_SUFFIX = ".att";

    /** Questions of one session; a longer conversation starts a new one. */
    public static final int MAX_TURNS = 200;
    /** Answers written at the same time for one owner. */
    public static final int MAX_RUNNING = 3;
    public static final int MAX_TITLE = 120;
    /** Length of a title made from the first question. */
    static final int AUTO_TITLE = 60;
    private static final long DAY = 24L * 60 * 60 * 1000;
    private static final Pattern ID = Pattern.compile("cs_[0-9a-f]{32}");
    private static final SecureRandom RANDOM = new SecureRandom();

    // ------------------------------------------------------------------
    // values
    // ------------------------------------------------------------------

    /** Whose sessions: the key is made by the server from the authenticated identity, never from a request. */
    public static final class Owner {
        public final String key;
        public final boolean agent;

        private Owner(final String key, final boolean agent) {
            this.key = key;
            this.agent = agent;
        }

        public static Owner account(final String username) {
            return new Owner("account:" + username, false);
        }

        /** The built-in and the Digest administrator: they have no account of their own and share one list. */
        public static Owner administrators() {
            return new Owner("admin", false);
        }

        /** The agent, not its token: a rotated token keeps the sessions. */
        public static Owner agent(final String agentId) {
            return new Owner("agent:" + agentId, true);
        }

        private static Owner of(final String key) {
            return new Owner(key, key.startsWith("agent:"));
        }
    }

    /** One session without its messages. */
    public static final class Session {
        public final String id;
        public final Owner owner;
        /** the only collection of this conversation; null: the whole index */
        public final String collection;
        /** the title given by the owner, or the start of the first question; empty without both */
        public final String title;
        public final long createdAt;
        /** the last answer, or the creation */
        public final long updatedAt;
        public final int turns;
        /** a title given by the owner */
        final String ownTitle;
        final int lastTurn;

        Session(final String id, final Owner owner, final String collection, final String ownTitle, final long createdAt, final List<Turn> turns) {
            this.id = id;
            this.owner = owner;
            this.collection = collection;
            this.ownTitle = ownTitle == null ? "" : ownTitle;
            this.title = !this.ownTitle.isEmpty() ? this.ownTitle : turns.isEmpty() ? "" : shorten(turns.get(0).question);
            this.createdAt = createdAt;
            this.turns = turns.size();
            this.lastTurn = turns.isEmpty() ? 0 : turns.get(turns.size() - 1).number;
            this.updatedAt = turns.isEmpty() ? createdAt : Math.max(createdAt, turns.get(turns.size() - 1).answeredAt);
        }

        JSONObject header() {
            return object("v", 1, "id", this.id, "owner", this.owner.key, "collection", this.collection, "title", this.ownTitle,
                    "createdAt", this.createdAt);
        }
    }

    /** A question with its answer. */
    public static final class Turn {
        /** unique within the session, ascending; a deleted number is not used again while later ones exist */
        public final int number;
        public final String question;
        /** the search mode the question was sent with */
        public final String search;
        public final String answer;
        public final JSONArray sources;
        public final JSONObject citations;
        /** the numbered search results the model saw, for follow-ups without a search; null when it did not search */
        public final String searchText;
        /** file name of the attachment, or null */
        public final String attachmentName;
        public final long askedAt;
        public final long answeredAt;

        public Turn(final int number, final String question, final String search, final String answer, final JSONArray sources,
                final JSONObject citations, final String searchText, final String attachmentName, final long askedAt, final long answeredAt) {
            this.number = number;
            this.question = question;
            this.search = search;
            this.answer = answer;
            this.sources = sources;
            this.citations = citations;
            this.searchText = searchText;
            this.attachmentName = attachmentName;
            this.askedAt = askedAt;
            this.answeredAt = answeredAt;
        }

        private JSONObject json() {
            return object("n", this.number, "question", this.question, "search", this.search, "answer", this.answer, "sources", this.sources,
                    "citations", this.citations, "searchText", this.searchText, "attachment", this.attachmentName, "askedAt", this.askedAt,
                    "answeredAt", this.answeredAt);
        }

        private static Turn of(final JSONObject o) throws JSONException {
            return new Turn(o.getInt("n"), o.getString("question"), text(o, "search"), o.getString("answer"), o.optJSONArray("sources"),
                    o.optJSONObject("citations"), text(o, "searchText"), text(o, "attachment"), o.optLong("askedAt"), o.optLong("answeredAt"));
        }
    }

    /** A file sent with a question: its name and its content as a data URL. */
    public static final class Attachment {
        public final String name;
        public final String dataUrl;

        public Attachment(final String name, final String dataUrl) {
            this.name = name;
            this.dataUrl = dataUrl;
        }
    }

    /** An answer being written. */
    public static final class Run {
        public final Session session;
        public final String question;
        public final long startedAt;
        private volatile boolean cancelled;

        Run(final Session session, final String question, final long startedAt) {
            this.session = session;
            this.question = question;
            this.startedAt = startedAt;
        }

        /** The session was deleted: nobody waits for this answer any more, and it is not stored. */
        public boolean cancelled() {
            return this.cancelled;
        }
    }

    /** A refusal with a stable reason: {@code not_found}, {@code too_many_sessions}, {@code session_full}, {@code answer_running}, {@code too_many_answers}, {@code daily_limit}. */
    public static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        public final String reason;

        Refused(final String reason) {
            super(reason);
            this.reason = reason;
        }
    }

    /** The limits, read again for every use (yacy.conf). */
    public static class Limits {
        public static final String SESSIONS_ACCOUNT = "scoutro.chat.sessions.account.max";
        public static final String SESSIONS_AGENT = "scoutro.chat.sessions.agent.max";
        public static final String AGENT_DAYS = "scoutro.chat.sessions.agent.days";
        public static final String AGENT_QUESTIONS = "scoutro.chat.agent.questions.day";

        /** Sessions one owner may keep. */
        public int sessions(final Owner owner) {
            return owner.agent ? value(SESSIONS_AGENT, 1000, 1, 20000) : value(SESSIONS_ACCOUNT, 200, 1, 5000);
        }

        /** Days after its last answer an agent's session is deleted; an account's sessions stay. */
        public int agentDays() {
            return value(AGENT_DAYS, 30, 1, 3650);
        }

        /** Questions one agent may ask per day (24 hours, counted since the start of the server). */
        public int agentQuestionsPerDay() {
            return value(AGENT_QUESTIONS, 500, 0, 1_000_000);
        }

        protected int value(final String key, final int preset, final int min, final int max) {
            final Switchboard sb = Switchboard.getSwitchboard();
            return Math.max(min, Math.min(max, sb == null ? preset : sb.getConfigInt(key, preset)));
        }
    }

    // ------------------------------------------------------------------
    // instance
    // ------------------------------------------------------------------

    private static ChatSessions instance;
    private static ScheduledExecutorService cleaner;

    private final Path dir;
    private final LongSupplier clock;
    public final Limits limits;
    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<String, Run> runs = new HashMap<>();
    /** per agent: the times of its questions within the last day */
    private final Map<String, java.util.ArrayDeque<Long>> questions = new HashMap<>();

    public ChatSessions(final File dir, final LongSupplier clock, final Limits limits) throws IOException {
        this.dir = dir.toPath();
        this.clock = clock;
        this.limits = limits;
        Files.createDirectories(this.dir);
        permissions(this.dir, "rwx------");
        load();
        expire();
    }

    /** The sessions of the running server, opened on first use. */
    public static synchronized ChatSessions get() throws IOException {
        if (instance == null) {
            final Switchboard sb = Switchboard.getSwitchboard();
            if (sb == null) throw new IOException("Scoutro is not initialized yet");
            instance = new ChatSessions(new File(sb.getDataPath(), RELATIVE_DIR), System::currentTimeMillis, new Limits());
        }
        return instance;
    }

    /** Opens the store at the start of the server and removes expired sessions every hour. Never fails the start. */
    public static synchronized void start() {
        if (cleaner != null) return;
        cleaner = Executors.newSingleThreadScheduledExecutor(r -> {
            final Thread t = new Thread(r, "scoutro-chat-sessions");
            t.setDaemon(true);
            return t;
        });
        cleaner.scheduleWithFixedDelay(() -> {
            try {
                get().expire();
            } catch (final IOException | RuntimeException e) {
                LOG.warn("chat sessions not cleaned up: " + e.getClass().getSimpleName());
            }
        }, 0L, 1L, TimeUnit.HOURS);
    }

    /**
     * Deletes the sessions of an identity that was removed (account deleted, agent revoked for good), or that is new under
     * a name used before. Never fails the change itself.
     *
     * @return the number of deleted sessions, or -1 when they could not be deleted (logged)
     */
    public static int ownerRemoved(final Owner owner) {
        try {
            return get().deleteAll(owner);
        } catch (final IOException | RuntimeException e) {
            LOG.warn("chat sessions of a removed identity not deleted: " + e.getClass().getSimpleName());
            return -1;
        }
    }

    public static synchronized void stop() {
        if (cleaner != null) cleaner.shutdownNow();
        cleaner = null;
        instance = null;
    }

    // ------------------------------------------------------------------
    // sessions
    // ------------------------------------------------------------------

    public synchronized Session create(final Owner owner, final String collection, final String title) throws Refused, IOException {
        return create(owner, collection, title, Collections.<Turn>emptyList(), Collections.<Integer, Attachment>emptyMap());
    }

    /** A new session with the turns of an earlier conversation; the attachments by turn number. */
    public synchronized Session create(final Owner owner, final String collection, final String title, final List<Turn> turns,
            final Map<Integer, Attachment> attachments) throws Refused, IOException {
        expire();
        if (count(owner) >= this.limits.sessions(owner)) throw new Refused("too_many_sessions");
        if (turns.size() > MAX_TURNS) throw new Refused("session_full");
        final byte[] random = new byte[16];
        RANDOM.nextBytes(random);
        final StringBuilder id = new StringBuilder("cs_");
        for (final byte b : random) id.append(String.format("%02x", b & 0xff));
        final Session session = new Session(id.toString(), owner, collection, title, this.clock.getAsLong(), turns);
        final Path home = this.dir.resolve(session.id);
        try {
            Files.createDirectory(home);
            permissions(home, "rwx------");
            for (final Map.Entry<Integer, Attachment> a : attachments.entrySet()) writeAttachment(home, a.getKey(), a.getValue());
            rewrite(session, turns);
        } catch (final IOException e) {
            remove(home);
            throw e;
        }
        this.sessions.put(session.id, session);
        return session;
    }

    /** The owner's sessions, the latest first. */
    public synchronized List<Session> list(final Owner owner) {
        expire();
        final List<Session> own = new ArrayList<>();
        for (final Session s : this.sessions.values()) if (s.owner.key.equals(owner.key)) own.add(s);
        own.sort(Comparator.comparingLong((Session s) -> s.updatedAt).reversed().thenComparing(s -> s.id));
        return own;
    }

    /** @throws Refused {@code not_found} for an unknown, a foreign, an expired and a deleted session alike */
    public synchronized Session get(final Owner owner, final String id) throws Refused {
        final Session s = id == null || !ID.matcher(id).matches() ? null : this.sessions.get(id);
        if (s == null || !s.owner.key.equals(owner.key) || expired(s)) throw new Refused("not_found");
        return s;
    }

    /** The questions and answers of a session, the first one first. */
    public synchronized List<Turn> turns(final Owner owner, final String id) throws Refused, IOException {
        return read(this.dir.resolve(get(owner, id).id)).turns;
    }

    /** The attachment of a turn as a data URL, or null. */
    public synchronized String attachment(final Owner owner, final String id, final int turn) throws Refused, IOException {
        final Path file = this.dir.resolve(get(owner, id).id).resolve(turn + ATTACHMENT_SUFFIX);
        return Files.isRegularFile(file) ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8) : null;
    }

    /** @param title the new title; empty: the start of the first question again */
    public synchronized Session rename(final Owner owner, final String id, final String title) throws Refused, IOException {
        final Session old = get(owner, id);
        final List<Turn> turns = read(this.dir.resolve(old.id)).turns;
        final Session renamed = new Session(old.id, old.owner, old.collection, title, old.createdAt, turns);
        rewrite(renamed, turns);
        this.sessions.put(old.id, renamed);
        return renamed;
    }

    /** Deletes a session with all its questions, answers and attachments; an answer being written is cancelled. */
    public synchronized void delete(final Owner owner, final String id) throws Refused, IOException {
        delete(get(owner, id));
    }

    /** Deletes every session of an owner that no longer exists; returns their number. */
    public synchronized int deleteAll(final Owner owner) throws IOException {
        int deleted = 0;
        for (final Session s : new ArrayList<>(this.sessions.values())) {
            if (!s.owner.key.equals(owner.key)) continue;
            delete(s);
            deleted++;
        }
        this.questions.remove(owner.key);
        return deleted;
    }

    /**
     * Deletes one question with its answer, or it and everything after it.
     *
     * @throws Refused {@code not_found} also for an unknown turn, {@code answer_running} while an answer is written
     */
    public synchronized Session deleteTurns(final Owner owner, final String id, final int number, final boolean following) throws Refused, IOException {
        final Session old = get(owner, id);
        if (this.runs.containsKey(old.id)) throw new Refused("answer_running");
        final Path home = this.dir.resolve(old.id);
        final List<Turn> kept = new ArrayList<>(), dropped = new ArrayList<>();
        boolean known = false;
        for (final Turn t : read(home).turns) {
            known |= t.number == number;
            (t.number == number || following && t.number > number ? dropped : kept).add(t);
        }
        if (!known) throw new Refused("not_found");
        final Session changed = new Session(old.id, old.owner, old.collection, old.ownTitle, old.createdAt, kept);
        rewrite(changed, kept);
        this.sessions.put(old.id, changed);
        for (final Turn t : dropped) Files.deleteIfExists(home.resolve(t.number + ATTACHMENT_SUFFIX));
        return changed;
    }

    // ------------------------------------------------------------------
    // answers
    // ------------------------------------------------------------------

    /**
     * Reserves the session for one answer; {@link #end} releases it.
     *
     * @throws Refused {@code not_found}, {@code session_full}, {@code answer_running} (this session),
     *         {@code too_many_answers} (this owner), {@code daily_limit} (this agent)
     */
    public synchronized Run begin(final Owner owner, final String id, final String question) throws Refused {
        final Session s = get(owner, id);
        if (this.runs.containsKey(s.id)) throw new Refused("answer_running");
        if (s.turns >= MAX_TURNS) throw new Refused("session_full");
        int running = 0;
        for (final Run r : this.runs.values()) if (r.session.owner.key.equals(owner.key)) running++;
        if (running >= MAX_RUNNING) throw new Refused("too_many_answers");
        final long now = this.clock.getAsLong();
        if (owner.agent) {
            final java.util.ArrayDeque<Long> asked = this.questions.computeIfAbsent(owner.key, k -> new java.util.ArrayDeque<>());
            while (!asked.isEmpty() && now - asked.peekFirst() >= DAY) asked.removeFirst();
            if (asked.size() >= this.limits.agentQuestionsPerDay()) throw new Refused("daily_limit");
            asked.addLast(now);
        }
        final Run run = new Run(s, question, now);
        this.runs.put(s.id, run);
        return run;
    }

    public synchronized void end(final Run run) {
        this.runs.remove(run.session.id, run);
    }

    /** The answer being written for this session, or null. */
    public synchronized Run running(final Session session) {
        return this.runs.get(session.id);
    }

    /**
     * Stores the question of a run with its complete answer.
     *
     * @return the session with this turn as its last one, or null when it was deleted while the answer was written
     */
    public synchronized Session store(final Run run, final String search, final Attachment attachment, final String answer,
            final JSONArray sources, final JSONObject citations, final String searchText) throws IOException {
        final Session old = this.sessions.get(run.session.id);
        if (run.cancelled || old == null || this.runs.get(old.id) != run) return null;
        final Path home = this.dir.resolve(old.id);
        final Turn turn = new Turn(old.lastTurn + 1, run.question, search, answer, sources, citations, searchText,
                attachment == null ? null : attachment.name, run.startedAt, this.clock.getAsLong());
        if (attachment != null) writeAttachment(home, turn.number, attachment);
        final List<Turn> turns = read(home).turns;
        append(home.resolve(LOG_FILE), turn.json());
        turns.add(turn);
        final Session changed = new Session(old.id, old.owner, old.collection, old.ownTitle, old.createdAt, turns);
        this.sessions.put(old.id, changed);
        return changed;
    }

    /** The number of the last turn of a session. */
    public static int lastTurn(final Session session) {
        return session.lastTurn;
    }

    // ------------------------------------------------------------------
    // files
    // ------------------------------------------------------------------

    private static final class Content {
        Session session;
        final List<Turn> turns = new ArrayList<>();
    }

    private void load() throws IOException {
        try (DirectoryStream<Path> homes = Files.newDirectoryStream(this.dir, Files::isDirectory)) {
            for (final Path home : homes) {
                if (!ID.matcher(home.getFileName().toString()).matches()) continue;
                if (!Files.isRegularFile(home.resolve(LOG_FILE))) {
                    remove(home); // creating or deleting this session was interrupted
                    continue;
                }
                try {
                    final Session s = read(home).session;
                    if (!s.id.equals(home.getFileName().toString())) throw new IOException("another session's file");
                    this.sessions.put(s.id, s);
                } catch (final IOException e) {
                    LOG.warn("chat session " + home.getFileName() + " is damaged and not listed: " + e.getMessage());
                }
            }
        }
    }

    /** A line that a crash left incomplete at the end is not part of the session. */
    private static Content read(final Path home) throws IOException {
        final String text = new String(Files.readAllBytes(home.resolve(LOG_FILE)), StandardCharsets.UTF_8);
        final Content content = new Content();
        JSONObject header = null;
        int start = 0;
        for (int end = text.indexOf('\n'); end >= 0; end = text.indexOf('\n', start)) {
            try {
                final JSONObject line = new JSONObject(text.substring(start, end));
                if (header == null) header = line;
                else content.turns.add(Turn.of(line));
            } catch (final JSONException e) {
                throw new IOException("unreadable line at character " + start);
            }
            start = end + 1;
        }
        if (header == null || header.optString("id").isEmpty() || header.optString("owner").isEmpty()) throw new IOException("no session line");
        content.session = new Session(header.optString("id"), Owner.of(header.optString("owner")), text(header, "collection"),
                header.optString("title"), header.optLong("createdAt"), content.turns);
        return content;
    }

    private void rewrite(final Session session, final Collection<Turn> turns) throws IOException {
        final StringBuilder text = new StringBuilder(session.header().toString()).append('\n');
        for (final Turn t : turns) text.append(t.json().toString()).append('\n');
        writeAtomically(this.dir.resolve(session.id).resolve(LOG_FILE), text.toString());
    }

    private static void append(final Path file, final JSONObject line) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "rw")) {
            long end = f.length();
            // an incomplete last line of an earlier crash gives way
            while (end > 0) {
                f.seek(end - 1);
                if (f.read() == '\n') break;
                end--;
            }
            f.seek(end);
            f.write((line.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            f.setLength(f.getFilePointer());
            f.getFD().sync();
        }
    }

    private static void writeAttachment(final Path home, final int turn, final Attachment attachment) throws IOException {
        writeAtomically(home.resolve(turn + ATTACHMENT_SUFFIX), attachment.dataUrl);
    }

    private static void writeAtomically(final Path target, final String content) throws IOException {
        final Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(tmp, content.getBytes(StandardCharsets.UTF_8));
        permissions(tmp, "rw-------");
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (final AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void permissions(final Path file, final String mode) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
        } catch (final UnsupportedOperationException | IOException e) {
            // not a POSIX file system: rely on the directory permissions
        }
    }

    private void delete(final Session s) throws IOException {
        final Run run = this.runs.remove(s.id);
        if (run != null) run.cancelled = true;
        remove(this.dir.resolve(s.id));
        this.sessions.remove(s.id);
    }

    /** The conversation first: a directory without it is no session any more, and the next start removes the rest. */
    private static void remove(final Path home) throws IOException {
        Files.deleteIfExists(home.resolve(LOG_FILE));
        if (!Files.isDirectory(home)) return;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(home)) {
            for (final Path file : files) Files.deleteIfExists(file);
        }
        Files.deleteIfExists(home);
    }

    private boolean expired(final Session s) {
        return s.owner.agent && this.clock.getAsLong() - s.updatedAt >= this.limits.agentDays() * DAY;
    }

    /** When an agent's session is deleted unless it is used again; 0: never. */
    public long expiresAt(final Session s) {
        return s.owner.agent ? s.updatedAt + this.limits.agentDays() * DAY : 0L;
    }

    synchronized void expire() {
        final Iterator<Session> all = new ArrayList<>(this.sessions.values()).iterator();
        while (all.hasNext()) {
            final Session s = all.next();
            if (!expired(s) || this.runs.containsKey(s.id)) continue;
            try {
                delete(s);
            } catch (final IOException e) {
                LOG.warn("expired chat session not deleted: " + e.getClass().getSimpleName());
            }
        }
    }

    private int count(final Owner owner) {
        int n = 0;
        for (final Session s : this.sessions.values()) if (s.owner.key.equals(owner.key)) n++;
        return n;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** The start of a question as a title: one line, cut at a word. */
    public static String shorten(final String question) {
        final String line = question.replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").trim();
        if (line.length() <= AUTO_TITLE) return line;
        int cut = line.lastIndexOf(' ', AUTO_TITLE - 1);
        if (cut < AUTO_TITLE / 2) cut = AUTO_TITLE - 1;
        if (Character.isHighSurrogate(line.charAt(cut - 1))) cut--;
        return line.substring(0, cut).trim() + "…";
    }

    private static String text(final JSONObject o, final String key) {
        return o.isNull(key) ? null : o.optString(key);
    }

    private static JSONObject object(final Object... keysAndValues) {
        final JSONObject o = new JSONObject(true);
        try {
            for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
                o.put((String) keysAndValues[i], keysAndValues[i + 1] == null ? JSONObject.NULL : keysAndValues[i + 1]);
            }
        } catch (final JSONException e) {
            throw new IllegalArgumentException(e);
        }
        return o;
    }
}
