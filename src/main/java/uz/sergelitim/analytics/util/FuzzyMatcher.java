package uz.sergelitim.analytics.util;

import org.apache.commons.text.similarity.LevenshteinDistance;
import uz.sergelitim.analytics.model.SchoolClass;
import uz.sergelitim.analytics.model.Student;

import java.util.List;
import java.util.Locale;

public class FuzzyMatcher {

    private static final LevenshteinDistance LEVENSHTEIN = new LevenshteinDistance();

    /**
     * Normalizes text: trims, lowercases, transliterates Cyrillic (Uzbek/Russian) to Latin, normalizes apostrophes.
     */
    public static String normalize(String input) {
        if (input == null) return "";
        String s = input.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case 'а' -> sb.append('a');
                case 'б' -> sb.append('b');
                case 'в' -> sb.append('v');
                case 'г' -> sb.append('g');
                case 'ғ' -> sb.append("g'");
                case 'д' -> sb.append('d');
                case 'е' -> sb.append('e');
                case 'ё' -> sb.append("yo");
                case 'ж' -> sb.append('j');
                case 'з' -> sb.append('z');
                case 'и' -> sb.append('i');
                case 'й' -> sb.append('y');
                case 'к' -> sb.append('k');
                case 'қ' -> sb.append('q');
                case 'л' -> sb.append('l');
                case 'м' -> sb.append('m');
                case 'н' -> sb.append('n');
                case 'о' -> sb.append('o');
                case 'п' -> sb.append('p');
                case 'р' -> sb.append('r');
                case 'с' -> sb.append('s');
                case 'т' -> sb.append('t');
                case 'у' -> sb.append('u');
                case 'ў' -> sb.append("o'");
                case 'ф' -> sb.append('f');
                case 'х', 'ҳ' -> sb.append('x');
                case 'ц' -> sb.append("ts");
                case 'ч' -> sb.append("ch");
                case 'ш' -> sb.append("sh");
                case 'щ' -> sb.append("sh");
                case 'ъ', 'ь' -> {}
                case 'ы' -> sb.append('i');
                case 'э' -> sb.append('e');
                case 'ю' -> sb.append("yu");
                case 'я' -> sb.append("ya");
                case '‘', '’', 'ʻ', 'ʼ', '`' -> sb.append('\'');
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * Converts Cyrillic Uzbek/Russian names to clean Uzbek Latin while preserving Latin text and capitalization.
     * Example: "Малика Олимова" -> "Malika Olimova", "Тўхтаев Жаҳонгир" -> "To'xtayev Jahongir".
     */
    public static String toUzbekLatinIfCyrillic(String input) {
        if (input == null || input.isBlank()) return input;
        if (!input.matches(".*[а-яА-ЯёЁўЎқҚғҒҳҲ].*")) {
            return input.trim();
        }
        String s = input.trim();
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean upper = Character.isUpperCase(ch);
            char lo = Character.toLowerCase(ch);
            String mapped = switch (lo) {
                case 'а' -> "a";
                case 'б' -> "b";
                case 'в' -> "v";
                case 'г' -> "g";
                case 'ғ' -> "g'";
                case 'д' -> "d";
                case 'е' -> (i == 0 || !Character.isLetter(s.charAt(i - 1))) ? "ye" : "e";
                case 'ё' -> "yo";
                case 'ж' -> "j";
                case 'з' -> "z";
                case 'и' -> "i";
                case 'й' -> "y";
                case 'к' -> "k";
                case 'қ' -> "q";
                case 'л' -> "l";
                case 'м' -> "m";
                case 'н' -> "n";
                case 'о' -> "o";
                case 'п' -> "p";
                case 'р' -> "r";
                case 'с' -> "s";
                case 'т' -> "t";
                case 'у' -> "u";
                case 'ў' -> "o'";
                case 'ф' -> "f";
                case 'х' -> "x";
                case 'ҳ' -> "h";
                case 'ц' -> "ts";
                case 'ч' -> "ch";
                case 'ш', 'щ' -> "sh";
                case 'ъ' -> "'";
                case 'ь' -> "";
                case 'ы' -> "i";
                case 'э' -> "e";
                case 'ю' -> "yu";
                case 'я' -> "ya";
                default -> String.valueOf(ch);
            };
            if (upper && !mapped.isEmpty()) {
                sb.append(Character.toUpperCase(mapped.charAt(0))).append(mapped.substring(1));
            } else {
                sb.append(mapped);
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    /**
     * Resolves class from user input (e.g. "9-Б", "9b", "9-02-a", "11-г", "7 v", "10 04 e").
     */
    public static SchoolClass matchClass(String rawInput, List<SchoolClass> classes) {
        if (rawInput == null || rawInput.isBlank() || classes == null || classes.isEmpty()) {
            return null;
        }

        String norm = normalize(rawInput).replaceAll("[^a-z0-9]", "");

        // 1. Exact match against code without symbols (e.g. 902a -> 9-02-A)
        for (SchoolClass sc : classes) {
            String cCode = normalize(sc.getCode()).replaceAll("[^a-z0-9]", "");
            if (cCode.equals(norm)) return sc;
        }

        // 2. Exact match against legacyCode without symbols (e.g. 9b -> 9-B)
        for (SchoolClass sc : classes) {
            String legCode = normalize(sc.getLegacyCode()).replaceAll("[^a-z0-9]", "");
            if (legCode.equals(norm)) return sc;
        }

        // 3. Match grade and letter / number
        // e.g. input "9 2" or "9 b" -> grade 9, 2nd class
        // Extract leading digits (grade)
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d+)(.*)$").matcher(norm);
        if (m.find()) {
            int grade;
            try {
                grade = Integer.parseInt(m.group(1));
            } catch (NumberFormatException e) {
                return null;
            }
            String rest = m.group(2).trim();

            List<SchoolClass> gradeClasses = classes.stream()
                    .filter(c -> c.getGrade() == grade)
                    .toList();

            if (!gradeClasses.isEmpty()) {
                if (rest.isEmpty() && gradeClasses.size() == 1) {
                    return gradeClasses.get(0);
                }

                // If rest is a letter: a=1, b=2, v=3, g=4, d=5, e=6
                int letterIndex = -1;
                if (rest.equals("a") || rest.equals("1") || rest.equals("01")) letterIndex = 0;
                else if (rest.equals("b") || rest.equals("2") || rest.equals("02")) letterIndex = 1;
                else if (rest.equals("v") || rest.equals("3") || rest.equals("03")) letterIndex = 2;
                else if (rest.equals("g") || rest.equals("4") || rest.equals("04")) letterIndex = 3;
                else if (rest.equals("d") || rest.equals("5") || rest.equals("05")) letterIndex = 4;
                else if (rest.equals("e") || rest.equals("6") || rest.equals("06")) letterIndex = 5;

                if (letterIndex >= 0 && letterIndex < gradeClasses.size()) {
                    return gradeClasses.get(letterIndex);
                }

                // Or if rest ends with letter, search in gradeClasses
                for (SchoolClass sc : gradeClasses) {
                    String scNorm = normalize(sc.getLegacyCode()).replaceAll("[^a-z0-9]", "");
                    if (scNorm.endsWith(rest)) return sc;
                }
            }
        }

        // 4. Closest Levenshtein distance (only if input contains a digit like a grade number)
        if (!norm.matches(".*\\d.*")) {
            return null;
        }
        SchoolClass bestMatch = null;
        int minDistance = Integer.MAX_VALUE;
        for (SchoolClass sc : classes) {
            int d1 = LEVENSHTEIN.apply(norm, normalize(sc.getCode()).replaceAll("[^a-z0-9]", ""));
            int d2 = LEVENSHTEIN.apply(norm, normalize(sc.getLegacyCode()).replaceAll("[^a-z0-9]", ""));
            int d = Math.min(d1, d2);
            if (d < minDistance) {
                minDistance = d;
                bestMatch = sc;
            }
        }

        int maxAllowed = norm.length() <= 3 ? 1 : 2;
        if (minDistance <= maxAllowed) {
            return bestMatch;
        }

        return null;
    }

    /**
     * Resolves student from user input with typo forgiveness (Levenshtein distance & word inclusion).
     */
    public static Student matchStudent(String rawInput, List<Student> students) {
        if (rawInput == null || rawInput.isBlank() || students == null || students.isEmpty()) {
            return null;
        }

        String targetNorm = normalize(rawInput).replaceAll("[^a-z0-9]", " ").replaceAll("\\s+", " ").trim();
        if (targetNorm.length() < 2) {
            return null;
        }

        // 1. Direct exact match or strong containment
        for (Student s : students) {
            String sNorm = normalize(s.getFullName()).replaceAll("[^a-z0-9]", " ").replaceAll("\\s+", " ").trim();
            if (sNorm.isEmpty()) continue;
            if (sNorm.equalsIgnoreCase(targetNorm)) {
                return s;
            }
            if (targetNorm.length() >= 5 && (sNorm.contains(targetNorm) || targetNorm.contains(sNorm))) {
                return s;
            }
        }

        // 2. Word-level token match (whole words or word prefixes >= 3 chars so "ali" won't match "malika")
        String[] targetTokens = targetNorm.split("\\s+");
        for (Student s : students) {
            String sNorm = normalize(s.getFullName()).replaceAll("[^a-z0-9]", " ").replaceAll("\\s+", " ").trim();
            String[] sWords = sNorm.split("\\s+");
            int matchedTokens = 0;
            for (String t : targetTokens) {
                if (t.length() < 3) continue;
                for (String sw : sWords) {
                    if (sw.equals(t) || (t.length() >= 4 && sw.startsWith(t))) {
                        matchedTokens++;
                        break;
                    }
                }
            }
            if (matchedTokens >= 2 || (targetTokens.length == 1 && targetTokens[0].length() >= 4 && matchedTokens == 1)) {
                return s;
            }
        }

        // 3. Levenshtein distance
        Student bestStudent = null;
        int minDistance = Integer.MAX_VALUE;
        String cleanTarget = targetNorm.replaceAll("\\s+", "");

        for (Student s : students) {
            String sNorm = normalize(s.getFullName()).replaceAll("[^a-z0-9]", "");
            if (sNorm.isEmpty()) continue;
            int dist = LEVENSHTEIN.apply(cleanTarget, sNorm);
            if (dist < minDistance) {
                minDistance = dist;
                bestStudent = s;
            }
        }

        // Allow up to ~25% typo tolerance
        if (bestStudent != null && minDistance <= Math.max(2, cleanTarget.length() / 4)) {
            return bestStudent;
        }

        return null;
    }

    /**
     * Normalizes certificate category.
     */
    public static String matchCategory(String rawInput) {
        if (rawInput == null) return "BOSHQA";
        String n = normalize(rawInput);
        if (n.contains("ielts")) return "IELTS";
        if (n.contains("cefr") || n.contains("dtm") || n.contains("milliy") || n.contains("toefl") || n.contains("duolingo") || n.contains("goethe") || n.contains("topik") || n.contains("hsk")) return "CEFR";
        if (n.matches(".*\\b(sat|act)\\b.*")) return "SAT";
        if (n.matches(".*\\b(it|python|java|javascript|js|code|coding|dastur|dasturlash|frontend|front-end|backend|back-end|cyber|cybersecurity|cs50|web|ai|robot|robototexnika)\\b.*")) return "IT";
        if (n.contains("olimp") || n.contains("olympiad")) return "OLIMPIADA";
        if (n.matches(".*\\b(fan|matematika|fizika|kimyo|biologiya|informatika|tarix|geografiya|ona tili|ingliz|rus|nemis)\\b.*")) return "FAN";
        return "BOSHQA";
    }
}
