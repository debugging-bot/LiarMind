// EmojiBubble.java (프로필 칸 옆에 잠깐 뜨는 이모티콘 말풍선) - 5주차 새로 작성
//  - 모서리가 둥근 흰 사각형 안에 이모티콘 그림(emoji_big, 128px 그대로)을 그린다.
//  - 말풍선처럼 보이도록 프로필 칸 쪽으로 꼬리(작은 삼각형)를 붙인다. 왼쪽 칸 옆이면 꼬리가 왼쪽, 오른쪽 칸 옆이면 오른쪽.
//  - 말풍선 몸통은 110×110(+꼬리, 높이 112로 프로필 칸 가운데에 맞춤)로 두고, 128px 그림은 줄이지 않고 가운데에 그린 뒤 몸통 밖으로 나가는 부분은 잘라낸다(clip).
//    그림 둘레의 흰 여백이 잘려 나가므로 캐릭터는 크게 보이고, 말풍선은 프로필 칸 위아래로 6씩만 나온다.
//  - Swing에는 둥근 사각형 부품이 없으므로 JPanel을 상속해 paintComponent에서 직접 그린다.
//    setOpaque(false)로 둥근 모서리 바깥은 투명하게 둔다 (뒤의 그림판이 비쳐 보임).
//  - show...()를 부르면 3초 동안 보였다가 javax.swing.Timer로 저절로 숨는다.
//  - WindowBuilder에서 쓸 수 있도록 매개변수 없는 생성자만 둔다.

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;

import javax.swing.ImageIcon;
import javax.swing.JPanel;
import javax.swing.Timer;

public class EmojiBubble extends JPanel {
    private static final long serialVersionUID = 1L;

    public static final int TAIL = 12;           // 꼬리 길이 (말풍선 몸통 바깥으로 나온 부분)
    private static final int ARC = 24;           // 모서리 둥근 정도
    private static final int SHOW_MS = 3000;     // 보여 주는 시간 (3초)

    private ImageIcon icon;                      // 보여 줄 이모티콘 (없으면 글자로 대신)
    private String fallbackText = "";            // 그림 파일이 없을 때 쓸 글자 (예: "웃음")
    private boolean tailLeft = true;             // 꼬리 방향: true면 왼쪽(왼쪽 프로필 칸 옆), false면 오른쪽
    private final Timer hideTimer;

    /**
     * Create the panel.
     */
    public EmojiBubble() {
        setPreferredSize(new Dimension(124, 112)); // 꼬리 12 + 몸통 110 + 테두리 여유 2
        setOpaque(false); // 둥근 모서리 바깥은 그리지 않음
        hideTimer = new Timer(SHOW_MS, new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                setVisible(false);
            }
        });
        hideTimer.setRepeats(false);
    }

    // 꼬리 방향 (WindowBuilder Properties에서도 바꿀 수 있게 get/set 한 쌍)
    public boolean isTailLeft() {
        return tailLeft;
    }

    public void setTailLeft(boolean tailLeft) {
        this.tailLeft = tailLeft;
        repaint();
    }

    // 이모티콘을 띄운다. 이미 떠 있으면 그림만 바꾸고 3초를 다시 센다 (EDT에서 호출)
    public void showEmoji(ImageIcon icon, String fallbackText) {
        this.icon = icon;
        this.fallbackText = fallbackText;
        setVisible(true);
        repaint();
        hideTimer.restart();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); // 둥근 모서리가 매끄럽게
        int w = getWidth(), h = getHeight();

        // 말풍선 모양 = 둥근 사각형 몸통 + 프로필 쪽 삼각형 꼬리. Area로 합쳐서 테두리를 한 번에 그리면 이음새 선이 생기지 않는다
        int bodyX = tailLeft ? TAIL : 1;
        int bodyW = w - TAIL - 2;
        RoundRectangle2D.Float body = new RoundRectangle2D.Float(bodyX, 1, bodyW, h - 3, ARC, ARC);
        Area shape = new Area(body);
        Path2D.Float tail = new Path2D.Float();
        int cy = h / 2;
        if (tailLeft) {
            tail.moveTo(1, cy);                  // 꼬리 끝 (프로필 칸 쪽)
            tail.lineTo(bodyX + 2, cy - 9);
            tail.lineTo(bodyX + 2, cy + 9);
        } else {
            tail.moveTo(w - 2, cy);
            tail.lineTo(bodyX + bodyW - 2, cy - 9);
            tail.lineTo(bodyX + bodyW - 2, cy + 9);
        }
        tail.closePath();
        shape.add(new Area(tail));

        // 흰 바탕
        g2.setColor(Color.WHITE);
        g2.fill(shape);

        if (icon != null) {
            // 128px 그림을 줄이지 않고 몸통 가운데에 그린다. clip으로 몸통 밖(그림 둘레 흰 여백)은 그려지지 않게 잘라낸다
            Shape oldClip = g2.getClip();
            g2.clip(body);
            g2.drawImage(icon.getImage(), bodyX + (bodyW - icon.getIconWidth()) / 2, (h - icon.getIconHeight()) / 2, null);
            g2.setClip(oldClip);
        } else {
            // 그림 파일이 없으면(GitHub에서 새로 받은 컴퓨터 등) 감정 이름을 글자로
            g2.setColor(new Color(60, 60, 60));
            g2.setFont(new Font("맑은 고딕", Font.BOLD, 18));
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(fallbackText, bodyX + (bodyW - fm.stringWidth(fallbackText)) / 2, (h + fm.getAscent() - fm.getDescent()) / 2);
        }

        // 하늘색 테두리는 그림 위에 마지막으로 그린다 (잘린 그림 가장자리를 테두리가 덮어 깔끔하게)
        g2.setColor(new Color(120, 170, 220));
        g2.setStroke(new BasicStroke(2f));
        g2.draw(shape);
        g2.dispose();
    }
}
