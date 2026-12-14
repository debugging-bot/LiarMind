// GameRoom.java - 게임 진행 상태 (3주차에 만들고 4, 5주차에 수정)
// 스레드는 아니고 UserService 스레드들과 타이머 스레드가 같이 쓰는 객체라서 public 메소드는 다 synchronized
// 소켓은 안 쓰고 이름으로만 구분함. 보낼 메시지는 Outbox에 담아서 줄에 넣음

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.BlockingQueue;

public class GameRoom {

    // 게임 단계
    public enum Phase { WAITING, DRAWING, VOTING, GUESSING }

    public static final int MIN_PLAYERS = 3; // 라이어 1 + 시민 2
    public static final int MAX_ROUNDS = 3; // 1~3바퀴
    public static final int TURN_SECONDS = 20; // 한 명 그리는 시간
    public static final int VOTE_SECONDS = 30;  // 투표 시간
    public static final int GUESS_SECONDS = 20; // 라이어 정답 시간

    // 보낼 메시지 하나 (to가 null이면 모두에게)
    public static class Out {
        public final String to;
        public final String msg;
        Out(String to, String msg) { this.to = to; this.msg = msg; }
    }

    // 보낼 메시지 목록, 타이머 요청, 게임 끝났는지
    public static class Outbox {
        public final List<Out> list = new ArrayList<>();
        public int timerSeconds = 0; // 0보다 크면 이 시간 뒤에 onTimeout 호출
        public int timerToken = 0;
        public boolean gameEnded = false;

        void all(String msg) { list.add(new Out(null, msg)); }
        void one(String to, String msg) { list.add(new Out(to, msg)); }
    }

    private final WordBank words;
    private final Random random = new Random();

    private Phase phase = Phase.WAITING;
    private List<String> players = new ArrayList<>(); // 이번 판 참가자 = 그리는 순서 (시작할 때 섞음)
    private final Map<String, Integer> scores = new LinkedHashMap<>(); // 점수는 판이 끝나도 유지
    private String liar, category, word;
    private int rounds, round, turnIndex;
    private final Map<String, String> votes = new HashMap<>(); // 투표한 사람 -> 지목한 사람
    private final Set<String> ready = new LinkedHashSet<>(); // 준비한 사람 (방장 제외)
    private List<String> candidates = null; // 재투표 후보, null이면 전부
    private int revoteCount = 0; // 재투표 몇 번째인지

    // 단계 번호. 타이머가 울렸을 때 번호가 다르면 지난 타이머라서 무시
    private int phaseToken = 0;

    // 보낼 메시지 줄. 잠금 안에서 넣어야 순서가 안 바뀜
    private final BlockingQueue<Outbox> outQueue;

    public GameRoom(WordBank words, BlockingQueue<Outbox> outQueue) {
        this.words = words;
        this.outQueue = outQueue;
    }

    // 서버에서 부르는 메소드 (결과는 줄에 넣기만 함)
    public synchronized void toggleReady(String requester, List<String> names) { post(toggleReady0(requester, names)); }
    public synchronized void usersChanged(List<String> names) { post(usersChanged0(names)); }
    public synchronized void start(String requester, List<String> names, String body) { post(start0(requester, names, body)); }
    public synchronized void next(String requester) { post(next0(requester)); }
    public synchronized void vote(String voter, String body) { post(vote0(voter, body)); }
    public synchronized void guess(String guesser, String body) { post(guess0(guesser, body)); }
    public synchronized void onTimeout(int token) { post(onTimeout0(token)); }
    public synchronized void playerLeft(String name) { post(playerLeft0(name)); }

    // 잠금 안에서 넣으니까 줄 순서 = 상태 바뀐 순서
    private void post(Outbox box) {
        if (!box.list.isEmpty() || box.timerSeconds > 0) outQueue.add(box);
    }

    public synchronized Phase getPhase() {
        return phase;
    }

    // 전체 지우기는 대기실에서만 (게임 중엔 /clear 이름으로 그린 사람 선만)
    public synchronized boolean canClear() {
        return phase == Phase.WAITING;
    }

    // 대기실은 누구나, 게임 중엔 차례인 사람만
    public synchronized boolean canDraw(String name) {
        if (phase == Phase.WAITING) return true;
        return phase == Phase.DRAWING && name.equals(currentDrawer());
    }

    // /ready: 누를 때마다 준비/취소
    // names: 서버가 복사해 준 접속자 목록 (0번 방장)
    private Outbox toggleReady0(String requester, List<String> names) {
        Outbox box = new Outbox();
        if (phase != Phase.WAITING) { box.one(requester, "/system 게임 중에는 준비를 바꿀 수 없습니다."); return box; }
        if (!names.isEmpty() && names.get(0).equals(requester)) { box.one(requester, "/system 방장은 준비하지 않아도 됩니다."); return box; }
        if (!ready.remove(requester)) ready.add(requester); // 있으면 취소, 없으면 준비
        box.all(readyMessage());
        return box;
    }

    // 접속자가 바뀌면 나간 사람이랑 새 방장을 준비 목록에서 빼고 다시 알림
    private Outbox usersChanged0(List<String> names) {
        Outbox box = new Outbox();
        ready.retainAll(names);
        if (!names.isEmpty()) ready.remove(names.get(0));
        if (phase == Phase.WAITING) box.all(readyMessage());
        return box;
    }

    // "/ready 이름1,이름2" (아무도 준비하지 않았으면 "/ready")
    private String readyMessage() {
        return ready.isEmpty() ? "/ready" : "/ready " + String.join(",", ready);
    }

    // /start 바퀴수
    // names: 접속자 목록 (0번 방장)
    private Outbox start0(String requester, List<String> names, String body) {
        Outbox box = new Outbox();
        if (phase != Phase.WAITING) { box.one(requester, "/system 이미 게임이 진행 중입니다."); return box; }
        if (names.isEmpty() || !names.get(0).equals(requester)) { box.one(requester, "/system 방장만 게임을 시작할 수 있습니다."); return box; }
        if (names.size() < MIN_PLAYERS) { box.one(requester, "/system " + MIN_PLAYERS + "명 이상이어야 시작할 수 있습니다."); return box; }
        int r;
        try {
            r = Integer.parseInt(body.trim());
        } catch (NumberFormatException e) {
            r = 0;
        }
        if (r < 1 || r > MAX_ROUNDS) { box.one(requester, "/system 바퀴 수는 1~" + MAX_ROUNDS + " 사이로 정해 주세요."); return box; }
        List<String> notReady = new ArrayList<>();
        for (String n : names.subList(1, names.size())) if (!ready.contains(n)) notReady.add(n);
        if (!notReady.isEmpty()) { box.one(requester, "/system 아직 준비하지 않은 사람이 있습니다: " + String.join(", ", notReady)); return box; }

        players = new ArrayList<>(names);
        Collections.shuffle(players, random); // 방장이 항상 먼저 그리지 않게
        ready.clear(); // 다음 판은 다시 준비
        for (String p : players) scores.putIfAbsent(p, 0);
        rounds = r;
        round = 1;
        turnIndex = 0;
        votes.clear();

        String[] cw = words.pick(random);
        category = cw[0];
        word = cw[1];
        liar = players.get(random.nextInt(players.size()));

        box.all("/clear"); // 대기실 낙서 지우고 시작
        box.all(readyMessage()); // 준비 목록 비움
        box.all("/system 게임을 시작합니다. (" + rounds + "바퀴, " + players.size() + "명)");
        box.all("/system 그리는 순서: " + String.join(" → ", players));
        for (String p : players) {
            if (p.equals(liar)) box.one(p, "/word " + category + " ?");  // 라이어는 카테고리만
            else box.one(p, "/word " + category + " " + word);
        }
        startTurn(box);
        return box;
    }

    // /next (그리는 사람만)
    private Outbox next0(String requester) {
        Outbox box = new Outbox();
        if (phase != Phase.DRAWING || !requester.equals(currentDrawer())) {
            box.one(requester, "/system 지금은 차례를 넘길 수 없습니다.");
            return box;
        }
        advanceTurn(box);
        return box;
    }

    // /vote 이름
    private Outbox vote0(String voter, String body) {
        Outbox box = new Outbox();
        String target = body.trim();
        if (phase != Phase.VOTING) { box.one(voter, "/system 지금은 투표 시간이 아닙니다."); return box; }
        if (!players.contains(voter)) { box.one(voter, "/system 이번 게임 참가자만 투표할 수 있습니다."); return box; }
        if (!players.contains(target)) { box.one(voter, "/system 없는 참가자입니다: " + target); return box; }
        if (target.equals(voter)) { box.one(voter, "/system 자기 자신에게는 투표할 수 없습니다."); return box; }
        if (candidates != null && !candidates.contains(target)) { box.one(voter, "/system 동점자 중에서만 투표할 수 있습니다: " + String.join(", ", candidates)); return box; }
        if (votes.containsKey(voter)) { box.one(voter, "/system 이미 투표했습니다."); return box; }
        votes.put(voter, target);
        box.all("/system " + voter + "님이 투표했습니다. (" + votes.size() + "/" + players.size() + ")");
        if (votes.size() == voterCount()) finishVote(box);
        return box;
    }

    // /guess 단어
    private Outbox guess0(String guesser, String body) {
        Outbox box = new Outbox();
        if (phase != Phase.GUESSING || !guesser.equals(liar)) {
            box.one(guesser, "/system 지금은 정답을 말할 수 없습니다.");
            return box;
        }
        String g = body.replace(" ", "").trim();
        box.all("/system 라이어 " + liar + "의 답: " + body.trim());
        if (g.equalsIgnoreCase(word.replace(" ", ""))) endGame(box, "LIAR");
        else endGame(box, "CITIZEN");
        return box;
    }

    // 타이머 스레드가 부름
    private Outbox onTimeout0(int token) {
        Outbox box = new Outbox();
        if (token != phaseToken) return box; // 지난 단계 타이머면 무시
        switch (phase) {
            case DRAWING:
                box.all("/system " + currentDrawer() + "님의 시간이 끝났습니다.");
                advanceTurn(box);
                break;
            case VOTING:
                box.all("/system 투표 시간이 끝났습니다.");
                finishVote(box);
                break;
            case GUESSING:
                box.all("/system 라이어가 시간 안에 답하지 못했습니다.");
                endGame(box, "CITIZEN");
                break;
            default:
                break;
        }
        return box;
    }

    // 게임 중 퇴장 (logout에서 부름)
    private Outbox playerLeft0(String name) {
        Outbox box = new Outbox();
        scores.remove(name);
        if (phase == Phase.WAITING || !players.contains(name)) return box;

        boolean wasDrawer = phase == Phase.DRAWING && name.equals(currentDrawer());
        int idx = players.indexOf(name);
        players.remove(idx);
        if (idx < turnIndex) turnIndex--; // 앞사람이 빠지면 차례 번호도 하나 당김

        if (name.equals(liar) || players.size() < MIN_PLAYERS) {
            box.all("/system " + (name.equals(liar) ? "라이어가 나가서" : "인원이 부족해서") + " 게임을 중단합니다.");
            endGame(box, "CANCEL");
            return box;
        }
        if (phase == Phase.DRAWING && wasDrawer) {
            if (turnIndex >= players.size()) { turnIndex = 0; round++; } // 마지막 사람이 나간 경우
            if (round > rounds) startVote(box);
            else startTurn(box);
        } else if (phase == Phase.VOTING) {
            votes.remove(name);
            votes.values().removeIf(t -> t.equals(name)); // 나간 사람한테 들어간 표는 무효
            if (candidates != null) {
                candidates.remove(name);
                if (candidates.size() == 1) { // 후보가 한 명만 남으면 그 사람으로
                    box.all("/system 동점자 " + name + "님이 나가서 " + candidates.get(0) + "님으로 정합니다.");
                    decide(box, candidates.get(0));
                    return box;
                }
            }
            if (votes.size() == voterCount()) finishVote(box);
        }
        return box;
    }

    // 여기부터는 잠금 안에서만 불림

    private String currentDrawer() {
        return players.get(turnIndex);
    }

    private void startTurn(Outbox box) {
        phase = Phase.DRAWING;
        phaseToken++;
        box.all("/turn " + currentDrawer() + " " + round + " " + TURN_SECONDS);
        box.timerSeconds = TURN_SECONDS;
        box.timerToken = phaseToken;
    }

    private void advanceTurn(Outbox box) {
        turnIndex++;
        if (turnIndex >= players.size()) { // 한 바퀴 끝
            turnIndex = 0;
            round++;
        }
        if (round > rounds) startVote(box);
        else startTurn(box);
    }

    private void startVote(Outbox box) {
        phase = Phase.VOTING;
        phaseToken++;
        votes.clear();
        candidates = null; // 첫 투표는 전원 후보
        revoteCount = 0;
        box.all("/votestart");
        box.all("/system 라이어라고 생각하는 사람에게 투표하세요. (" + VOTE_SECONDS + "초)");
        box.timerSeconds = VOTE_SECONDS;
        box.timerToken = phaseToken;
    }

    // 모두 투표하면 바로 집계
    private int voterCount() {
        return players.size();
    }

    // 표 세기
    // 아무도 안 찍으면 라이어 승리, 동점이면 동점자끼리 다시 투표
    // 표를 바꾸거나 안 찍는 사람이 있으면 동점이 깨지니까 끝없이 돌지는 않음
    private void finishVote(Outbox box) {
        Map<String, Integer> count = new LinkedHashMap<>();
        for (String t : votes.values()) count.merge(t, 1, Integer::sum);
        int max = 0;
        for (int c : count.values()) max = Math.max(max, c);
        List<String> top = new ArrayList<>();
        for (Map.Entry<String, Integer> e : count.entrySet()) if (e.getValue() == max) top.add(e.getKey());

        StringBuilder sb = new StringBuilder("/system 투표 결과:");
        if (count.isEmpty()) sb.append(" 투표 없음");
        for (Map.Entry<String, Integer> e : count.entrySet()) sb.append(" ").append(e.getKey()).append(" ").append(e.getValue()).append("표");
        box.all(sb.toString());

        if (top.isEmpty()) {
            box.all("/system 아무도 투표하지 않아서 라이어를 찾지 못했습니다.");
            endGame(box, "LIAR");
        } else if (top.size() > 1) {
            startRevote(box, top);
        } else {
            decide(box, top.get(0));
        }
    }

    // 동점자만 후보로 다시 투표 (또 동점이면 또 부름)
    private void startRevote(Outbox box, List<String> tied) {
        phaseToken++; // 첫 투표 타이머 무효
        votes.clear();
        candidates = new ArrayList<>(tied);
        revoteCount++;
        box.all("/system " + (revoteCount == 1 ? "동점입니다! " : "또 동점입니다! (다시 투표 " + revoteCount + "번째) ")
                + String.join(", ", tied) + " 중에서 다시 투표하세요. (" + VOTE_SECONDS + "초)");
        box.all("/votestart " + String.join(",", tied));
        box.timerSeconds = VOTE_SECONDS;
        box.timerToken = phaseToken;
    }

    // 지목된 사람이 라이어가 아니면 라이어 승리, 맞으면 정답 기회
    private void decide(Outbox box, String chosen) {
        if (!chosen.equals(liar)) {
            box.all("/system " + chosen + "님은 라이어가 아닙니다.");
            endGame(box, "LIAR");
        } else {
            phase = Phase.GUESSING;
            phaseToken++;
            box.all("/guessstart " + liar);
            box.all("/system " + liar + "님이 라이어였습니다! 제시어를 맞히면 라이어가 이깁니다. (" + GUESS_SECONDS + "초)");
            box.timerSeconds = GUESS_SECONDS;
            box.timerToken = phaseToken;
        }
    }

    // 결과, 점수 보내고 대기실로
    private void endGame(Outbox box, String winner) {
        if (winner.equals("CITIZEN")) {
            for (String p : players) if (!p.equals(liar)) scores.merge(p, 1, Integer::sum);
        } else if (winner.equals("LIAR")) {
            if (players.contains(liar)) scores.merge(liar, 2, Integer::sum);
        }
        box.all("/result " + winner + " " + liar + " " + word);
        box.all("/score " + scoreList());
        phase = Phase.WAITING;
        phaseToken++; // 남은 타이머 무효
        votes.clear();
        candidates = null;
        revoteCount = 0;
        box.gameEnded = true;
    }

    private String scoreList() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : scores.entrySet()) {
            if (sb.length() > 0) sb.append(",");
            sb.append(e.getKey()).append(":").append(e.getValue());
        }
        return sb.toString();
    }
}
