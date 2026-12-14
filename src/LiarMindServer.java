// LiarMindServer.java - 라이어마인드 서버
// 수업 예제 JavaChatServer를 바탕으로 만듦
// 1주차: 로그인 검사, 접속자 목록, 채팅 / 2주차: /draw, /clear 중계
// 3주차: 게임 진행(GameRoom), 타이머 / 4주차: 준비, 캐릭터 번호, 보내는 스레드
// 5주차: 이모티콘, 대기실 낙서 다시 보내기

import java.awt.EventQueue;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.Vector;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;

public class LiarMindServer extends JFrame {
    private static final long serialVersionUID = 1L;

    public static final int MAX_USERS = 8; // 프로필 칸이 8개
    public static final int MAX_NAME_LENGTH = 10; // 프로필 칸에 들어가는 길이
    public static final int AVATAR_COUNT = 8; // avatar1.png ~ avatar8.png
    public static final int EMOJI_COUNT = 6; // 캐릭터마다 이모티콘 6개
    public static final int MAX_LOBBY_DRAWS = 20000; // 너무 많이 쌓이지 않게
    public static final int MAX_STROKE_WIDTH = 50; // 굵기 최대값
    private final Random random = new Random();

    private JPanel contentPane;
    private JTextArea textArea;
    private JTextField txtPortNumber;
    private JButton btnServerStart;

    private ServerSocket socket; // 서버소켓

    // 로그인한 사람만 넣음. 0번이 방장
    private Vector<UserService> UserVec = new Vector<>();

    // true면 새 접속 거부 (/start 때 true, 게임 끝나면 false)
    private volatile boolean gameStarted = false;

    // 대기실 낙서 기록. 늦게 들어온 사람한테 다시 보내줌
    // 기록하고 나서 보내야 그 사이에 들어온 사람이 안 빠짐
    private final List<String> lobbyDraws = new ArrayList<>();

    private final WordBank words = new WordBank("words.txt"); // 제시어 목록
    // GameRoom이 보낼 메시지를 넣는 줄 (GameSender가 꺼내서 보냄)
    private final BlockingQueue<GameRoom.Outbox> outQueue = new LinkedBlockingQueue<>();
    private final GameRoom game = new GameRoom(words, outQueue); // 게임 상태
    private final Timer timer = new Timer(true); // 차례, 투표 시간 재는 타이머

    public static void main(String[] args) {
        EventQueue.invokeLater(new Runnable() {
            public void run() {
                try {
                    LiarMindServer frame = new LiarMindServer();
                    frame.setVisible(true);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });
    }

    public LiarMindServer() {
        setTitle("LiarMind Server");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setBounds(100, 100, 420, 460);
        contentPane = new JPanel();
        contentPane.setBorder(new EmptyBorder(5, 5, 5, 5));
        setContentPane(contentPane);
        contentPane.setLayout(null);

        JScrollPane scrollPane = new JScrollPane();
        scrollPane.setBounds(12, 10, 380, 318);
        contentPane.add(scrollPane);

        textArea = new JTextArea();
        textArea.setEditable(false);
        scrollPane.setViewportView(textArea);

        JLabel lblNewLabel = new JLabel("Port Number");
        lblNewLabel.setBounds(12, 338, 87, 26);
        contentPane.add(lblNewLabel);

        txtPortNumber = new JTextField();
        txtPortNumber.setHorizontalAlignment(SwingConstants.CENTER);
        txtPortNumber.setText("30000");
        txtPortNumber.setBounds(111, 338, 281, 26);
        contentPane.add(txtPortNumber);
        txtPortNumber.setColumns(10);

        btnServerStart = new JButton("Server Start");
        btnServerStart.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                try {
                    socket = new ServerSocket(Integer.parseInt(txtPortNumber.getText().trim()));
                } catch (NumberFormatException | IOException e1) {
                    // 포트가 이미 쓰이고 있으면 여기서 멈춤
                    AppendText("서버 시작 실패: " + e1.getMessage());
                    return;
                }
                AppendText("LiarMind Server Running.. (port " + txtPortNumber.getText().trim() + ")");
                AppendText("제시어: " + words.summary());
                btnServerStart.setText("LiarMind Server Running..");
                btnServerStart.setEnabled(false); // 서버를 더이상 실행시키지 못 하게 막는다
                txtPortNumber.setEnabled(false);  // 더이상 포트번호 수정못 하게 막는다
                AcceptServer accept_server = new AcceptServer();
                accept_server.start();
                GameSender sender = new GameSender();
                sender.setDaemon(true); // 서버 끄면 같이 끝나게
                sender.start();
            }
        });
        btnServerStart.setBounds(12, 374, 380, 35);
        contentPane.add(btnServerStart);

        // 창 닫을 때 서버소켓을 닫아서 accept() 대기를 끝냄
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                closeServerSocket();
            }
        });
    }

    private void closeServerSocket() {
        try {
            if (socket != null && !socket.isClosed()) socket.close();
        } catch (IOException e) {
            // 종료 중이므로 무시
        }
    }

    // 게임 메시지 보내는 스레드. 하나만 둬야 보낸 순서가 안 꼬임
    class GameSender extends Thread {
        public void run() {
            while (true) {
                try {
                    send(outQueue.take()); // 비어 있으면 기다림
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    // 새로운 참가자 accept() 하고 user thread를 새로 생성한다.
    class AcceptServer extends Thread {
        public void run() {
            while (!socket.isClosed()) {
                try {
                    AppendText("Waiting clients ...");
                    Socket client_socket = socket.accept(); // accept가 일어나기 전까지는 무한 대기중
                    client_socket.setTcpNoDelay(true); // 그림 좌표처럼 작은 메시지 바로 보내기
                    AppendText("새로운 연결 from " + client_socket.getRemoteSocketAddress());
                    // 로그인은 UserService 안에서 처리 (생성자에서 readUTF 하면 다른 사람 accept가 멈춤)
                    UserService new_user = new UserService(client_socket);
                    new_user.start();
                } catch (IOException e) {
                    if (socket.isClosed()) {
                        AppendText("서버소켓이 닫혀서 접속 대기를 종료합니다.");
                        break;
                    }
                    AppendText("!!!! accept 에러 발생... !!!!");
                }
            }
        }
    }

    // JTextArea에 문자열 출력 (여러 스레드에서 불러서 invokeLater 사용)
    public void AppendText(String str) {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                textArea.append(str + "\n");
                textArea.setCaretPosition(textArea.getText().length());
            }
        });
    }

    // "이름1,이름2,..." (0번이 방장)
    private String makeUserList() {
        StringBuilder sb = new StringBuilder();
        synchronized (UserVec) {
            for (int i = 0; i < UserVec.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(UserVec.get(i).UserName);
            }
        }
        return sb.toString();
    }

    // 로그인한 모든 사용자에게 전송
    public void WriteAll(String msg) {
        // 보내는 중에 누가 나가도 괜찮게 복사해서 보냄
        Vector<UserService> copy;
        synchronized (UserVec) {
            copy = new Vector<>(UserVec);
        }
        for (UserService user : copy) {
            user.WriteOne(msg);
        }
    }

    // "이름:번호,..." (순서는 /users와 같음)
    private String makeAvatarList() {
        StringBuilder sb = new StringBuilder();
        synchronized (UserVec) {
            for (int i = 0; i < UserVec.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(UserVec.get(i).UserName).append(":").append(UserVec.get(i).avatar);
            }
        }
        return sb.toString();
    }

    // 안 쓰는 캐릭터 번호 하나 랜덤으로 (UserVec 잠금 안에서 호출)
    private int pickAvatar() {
        List<Integer> free = new ArrayList<>();
        for (int n = 1; n <= AVATAR_COUNT; n++) free.add(n);
        for (UserService u : UserVec) free.remove(Integer.valueOf(u.avatar));
        return free.get(random.nextInt(free.size())); // 최대 8명이라 항상 하나는 남음
    }

    // 목록 바뀔 때마다 /users, /avatars, /ready 전송
    public void sendUserList() {
        String list = makeUserList();
        int count = list.isEmpty() ? 0 : list.split(",").length; // 실제로 보낸 목록으로 셈
        WriteAll("/users " + list);
        WriteAll("/avatars " + makeAvatarList());
        AppendText("현재 참가자(" + count + "명): " + list);
        synchronized (UserVec) { // 잠금 순서: UserVec -> GameRoom
            game.usersChanged(copyNames()); // 나간 사람, 새 방장은 준비 목록에서 뺌
        }
    }

    // 이름 목록 복사 (UserVec 잠금 안에서 호출)
    private List<String> copyNames() {
        List<String> names = new ArrayList<>();
        for (UserService u : UserVec) names.add(u.UserName);
        return names;
    }

    // 이모티콘 번호 1~6인지
    private boolean isValidEmoji(String body) {
        try {
            int n = Integer.parseInt(body.trim());
            return n >= 1 && n <= EMOJI_COUNT;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // /draw 값 검사: 정수 6개, 굵기 1~50
    // 이상한 값이 가면 받는 쪽에서 숫자 변환 오류가 남
    private boolean isValidDraw(String body) {
        String[] v = body.trim().split(" ");
        if (v.length != 6) return false;
        try {
            for (String s : v) Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return false;
        }
        int width = Integer.parseInt(v[5]);
        return width >= 1 && width <= MAX_STROKE_WIDTH;
    }

    // 대기실 낙서
    private void addLobbyDraw(String draw) {
        synchronized (lobbyDraws) {
            if (lobbyDraws.size() < MAX_LOBBY_DRAWS) lobbyDraws.add(draw);
        }
    }

    private void clearLobbyDraws() {
        synchronized (lobbyDraws) {
            lobbyDraws.clear();
        }
    }

    // 새로 들어온 사람한테 지금까지 낙서 보내기
    private void sendLobbyDraws(UserService user) {
        List<String> copy;
        synchronized (lobbyDraws) {
            copy = new ArrayList<>(lobbyDraws);
        }
        for (String d : copy) user.WriteOne("/draw " + d);
        if (!copy.isEmpty()) AppendText("[" + user.UserName + "] 대기실 낙서 " + copy.size() + "개 전송");
    }

    // 이름으로 접속자 찾기 (없으면 null)
    private UserService findUser(String name) {
        synchronized (UserVec) {
            for (UserService u : UserVec) {
                if (u.UserName.equals(name)) return u;
            }
        }
        return null;
    }

    // GameSender가 부름
    private void send(GameRoom.Outbox box) {
        for (GameRoom.Out o : box.list) {
            if (o.to == null) {
                WriteAll(o.msg);
                AppendText("[게임] " + o.msg);
            } else {
                UserService u = findUser(o.to);
                if (u != null) u.WriteOne(o.msg);
                AppendText("[게임 → " + o.to + "] " + o.msg);
            }
        }
        if (box.gameEnded) {
            gameStarted = false; // 다시 입장 가능
            clearLobbyDraws(); // 게임 그림은 기록 안 함
        }
        if (box.timerSeconds > 0) {
            final int token = box.timerToken;
            // 그 사이 단계가 바뀌었으면 GameRoom에서 무시함
            timer.schedule(new TimerTask() {
                public void run() {
                    game.onTimeout(token); // 결과는 줄로 들어감
                }
            }, box.timerSeconds * 1000L);
        }
    }

    // 닉네임 검사. 문제 없으면 null, 있으면 거부 이유
    // 인원 확인이랑 목록 추가를 한 번에 해야 해서 UserVec 잠금
    private String tryLogin(UserService user, String name) {
        if (name.isEmpty()) return "empty";                    // 이름 없음
        if (name.contains(" ") || name.contains(",")) return "invalid"; // 공백, 쉼표는 메시지 구분자라 안 됨
        if (name.length() > MAX_NAME_LENGTH) return "toolong"; // 너무 긴 이름
        synchronized (UserVec) {
            if (gameStarted) return "started"; // 게임 중
            if (UserVec.size() >= MAX_USERS) return "full"; // 8명 꽉 참
            for (UserService u : UserVec) {
                if (u.UserName.equals(name)) return "duplicate"; // 중복
            }
            user.UserName = name;
            user.avatar = pickAvatar(); // 겹치지 않는 캐릭터
            UserVec.add(user); // 통과한 사람만 추가
        }
        return null;
    }

    // User 당 생성되는 Thread
    class UserService extends Thread {
        private Socket client_socket;
        private DataInputStream dis;
        private DataOutputStream dos;
        private String UserName = "";
        private int avatar = 0; // 캐릭터 번호 1~8
        private boolean loggedIn = false;
        private boolean closed = false;

        public UserService(Socket client_socket) {
            this.client_socket = client_socket;
            try {
                dis = new DataInputStream(client_socket.getInputStream());
                dos = new DataOutputStream(client_socket.getOutputStream());
            } catch (IOException e) {
                AppendText("userService error");
                closeSocket();
            }
        }

        // 이 사용자에게만 전송
        // 여러 스레드가 같이 쓰면 섞여서 synchronized
        // logout()은 잠금 밖에서 부름 (둘이 동시에 끊길 때 교착 상태 방지)
        public void WriteOne(String msg) {
            boolean failed = false;
            synchronized (this) {
                if (closed) return;
                try {
                    dos.writeUTF(msg);
                } catch (IOException e) {
                    failed = true;
                }
            }
            if (failed) {
                AppendText("dos.write() error (" + UserName + ")");
                logout();
            }
        }

        private void closeSocket() {
            closed = true;
            try {
                if (dis != null) dis.close();
                if (dos != null) dos.close();
                if (client_socket != null) client_socket.close();
            } catch (IOException e) {
                // 이미 닫힌 경우 무시
            }
        }

        // 퇴장 처리. readUTF 오류, writeUTF 오류, /exit 어디서 와도 한 번만 실행
        public void logout() {
            synchronized (this) {
                if (closed) return;
                closeSocket();
            }
            if (!loggedIn) return; // 로그인 전이면 목록에 없음

            boolean removed;
            synchronized (UserVec) {
                removed = UserVec.remove(this);
            }
            if (removed) {
                AppendText("[" + UserName + "] 퇴장");
                WriteAll("/system " + UserName + "님이 퇴장했습니다.");
                sendUserList(); // 방장이 나가면 다음 사람이 방장
                game.playerLeft(UserName); // 게임 중이면 차례, 투표 정리
            }
        }

        // /start 바퀴수 (방장만)
        // 목록 복사랑 gameStarted = true를 같이 해야 시작 순간 들어온 사람이 안 낌
        // 잠금 순서: UserVec -> GameRoom
        private void startGame(String body) {
            synchronized (UserVec) {
                game.start(UserName, copyNames(), body);
                if (game.getPhase() != GameRoom.Phase.WAITING) {
                    gameStarted = true;
                    clearLobbyDraws(); // 대기실 낙서 기록도 비움
                }
            }
        }

        // 첫 메시지는 /login 닉네임
        private boolean handleLogin() throws IOException {
            String line = dis.readUTF().trim();
            String[] parts = line.split(" ", 2);
            if (!parts[0].equals("/login")) {
                WriteOne("/reject login_required");
                return false;
            }
            String name = parts.length > 1 ? parts[1].trim() : "";
            String reason = tryLogin(this, name);
            if (reason != null) {
                AppendText("접속 거부(" + reason + "): " + name);
                WriteOne("/reject " + reason);
                return false;
            }
            loggedIn = true;
            AppendText("[" + UserName + "] 입장");
            WriteOne("/loginok " + UserName); // 본인에게
            WriteAll("/system " + UserName + "님이 입장했습니다."); // 모두에게 입장 알림
            sendUserList(); // 프로필 칸 갱신
            sendLobbyDraws(this); // 먼저 그려진 낙서
            return true;
        }

        public void run() {
            try {
                if (!handleLogin()) {
                    closeSocket();
                    return;
                }
                while (!closed) {
                    String msg = dis.readUTF().trim();

                    // "/명령어 나머지"로 나눔 (채팅은 나머지에 공백이 있을 수 있음)
                    String[] parts = msg.split(" ", 2);
                    String cmd = parts[0];
                    String body = parts.length > 1 ? parts[1] : "";

                    // /draw는 1초에 수십 개씩 와서 로그에 안 찍음
                    if (!cmd.equals("/draw")) AppendText(UserName + " > " + msg);

                    switch (cmd) {
                        case "/chat": // 보낸 사람 이름 붙여서 모두에게
                            if (!body.isEmpty()) WriteAll("/chat " + UserName + " " + body);
                            break;

                        case "/draw": // "/draw x1 y1 x2 y2 색 굵기"
                            // 보낸 사람한테도 다시 보내야 모든 화면 그림이 같음
                            // 게임 중엔 차례인 사람 것만 (너무 많이 와서 안내 없이 무시)
                            if (!game.canDraw(UserName)) break;
                            if (isValidDraw(body)) {
                                if (game.canClear()) addLobbyDraw(body.trim()); // 대기실이면 기록
                                WriteAll("/draw " + body.trim());
                            } else {
                                AppendText(UserName + " > 잘못된 /draw 무시: " + body);
                            }
                            break;

                        case "/clear": // 대기실은 전체, 게임 중엔 그린 사람 선만
                            if (game.canClear()) { clearLobbyDraws(); WriteAll("/clear"); } // 대기실
                            else if (game.canDraw(UserName)) WriteAll("/clear " + UserName); // 게임 중
                            else WriteOne("/system 지금은 그림을 지울 수 없습니다.");
                            break;

                        case "/emo": // "/emo 번호" -> "/emo 이름 번호"
                            // 그림은 받는 쪽에서 보낸 사람 캐릭터로 고름
                            if (isValidEmoji(body)) WriteAll("/emo " + UserName + " " + body.trim());
                            else WriteOne("/system 이모티콘 번호가 올바르지 않습니다.");
                            break;

                        case "/ready": // 준비/취소 (방장 빼고)
                            synchronized (UserVec) { // 잠금 순서: UserVec -> GameRoom
                                game.toggleReady(UserName, copyNames());
                            }
                            break;

                        case "/start": // 방장만
                            startGame(body);
                            break;

                        case "/next": // 그리는 사람만
                            game.next(UserName);
                            break;

                        case "/vote": // 투표
                            game.vote(UserName, body);
                            break;

                        case "/guess": // 라이어 정답
                            game.guess(UserName, body);
                            break;

                        case "/exit": // 종료 명령
                            logout();
                            return;

                        default:
                            WriteOne("/system 알 수 없는 명령어입니다: " + cmd);
                            break;
                    }
                }
            } catch (IOException e) {
                // 창을 그냥 닫으면 readUTF에서 예외 -> 퇴장 처리
                logout();
            }
        }
    }
}