// WordBank.java - words.txt 제시어 목록 (3주차)
// 한 줄에 카테고리,제시어 (#이나 빈 줄은 건너뜀). 파일이 없으면 기본 목록 사용

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public class WordBank {
    private final Map<String, List<String>> map = new LinkedHashMap<>();
    private String source; // 로그용

    public WordBank(String fileName) {
        Path path = Paths.get(fileName);
        try {
            // 한글 때문에 UTF-8
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                add(line);
            }
            source = path.toAbsolutePath().toString();
        } catch (IOException e) {
            source = "기본 목록 (" + fileName + " 읽기 실패: " + e.getMessage() + ")";
        }
        if (map.isEmpty()) {
            add("동물,호랑이");
            add("동물,기린");
            add("음식,떡볶이");
            add("음식,피자");
            add("장소,놀이공원");
            add("장소,도서관");
            if (!source.startsWith("기본")) source = "기본 목록 (" + fileName + "에 제시어가 없음)";
        }
    }

    private void add(String line) {
        line = line.trim();
        if (line.isEmpty() || line.startsWith("#")) return;
        String[] cw = line.split(",", 2);
        if (cw.length < 2) return;
        String category = cw[0].trim();
        String word = cw[1].trim();
        // 카테고리에 공백 있으면 메시지가 깨짐
        if (category.isEmpty() || word.isEmpty() || category.contains(" ")) return;
        map.computeIfAbsent(category, k -> new ArrayList<>()).add(word);
    }

    // 카테고리 하나 고르고 그 안에서 제시어 하나
    public String[] pick(Random random) {
        List<String> categories = new ArrayList<>(map.keySet());
        String category = categories.get(random.nextInt(categories.size()));
        List<String> list = map.get(category);
        return new String[] { category, list.get(random.nextInt(list.size())) };
    }

    public String summary() {
        int total = 0;
        for (List<String> l : map.values()) total += l.size();
        return map.size() + "개 카테고리, 제시어 " + total + "개 - " + source;
    }
}
