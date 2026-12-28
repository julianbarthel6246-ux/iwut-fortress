use std::collections::{BTreeMap, BTreeSet};

use serde::Serialize;

use crate::models::{CourseChangeNotice, CourseItem, GradeItem, GradeSummary, TermGradeSummary};
use crate::time::{term_class_time_ms, MAX_SECTION, MAX_WEEK, SECTION_TIMES};

/// Deduplicates imported courses against lab courses with identical `name`,
/// `day_of_week`, and overlapping sections. Lab and manual courses are kept verbatim.
pub fn dedupe_courses(courses: Vec<CourseItem>) -> Vec<CourseItem> {
    let labs: Vec<CourseItem> = courses
        .iter()
        .filter(|c| c.source == "lab")
        .cloned()
        .collect();
    if labs.is_empty() {
        return courses;
    }

    let mut result = Vec::with_capacity(courses.len());
    for c in courses {
        if c.source == "lab" || c.source == "manual" {
            result.push(c);
            continue;
        }

        let overlapping: Vec<&CourseItem> = labs
            .iter()
            .filter(|l| {
                l.name == c.name
                    && l.day_of_week == c.day_of_week
                    && l.section_start <= c.section_end
                    && c.section_start <= l.section_end
            })
            .collect();
        if overlapping.is_empty() {
            result.push(c);
            continue;
        }

        let mut remaining_weeks = Vec::new();
        for w in c.week_start..=c.week_end {
            if !overlapping.iter().any(|l| l.week_start <= w && w <= l.week_end) {
                remaining_weeks.push(w);
            }
        }
        for (week_start, week_end) in weeks_to_ranges(&remaining_weeks) {
            let mut split = c.clone();
            split.week_start = week_start;
            split.week_end = week_end;
            result.push(split);
        }
    }
    result
}

fn weeks_to_ranges(sorted_weeks: &[u8]) -> Vec<(u8, u8)> {
    let Some(&first) = sorted_weeks.first() else {
        return Vec::new();
    };
    let mut ranges = Vec::new();
    let mut start = first;
    let mut end = first;
    for &w in &sorted_weeks[1..] {
        if w == end {
            continue;
        } else if w == end + 1 {
            end = w;
        } else {
            ranges.push((start, end));
            start = w;
            end = w;
        }
    }
    ranges.push((start, end));
    ranges
}

#[derive(Clone)]
struct EvaluatedGrade<'a> {
    term: &'a str,
    credits: f64,
    effective_gp: Option<f64>,
    numeric_score: Option<f64>,
    passed_non_gpa: bool,
    earned_credit: bool,
}

fn round4(v: f64) -> f64 {
    if !v.is_finite() {
        0.0
    } else {
        (v * 10_000.0).round() / 10_000.0
    }
}

fn evaluate_grade(grade: &GradeItem) -> Option<EvaluatedGrade<'_>> {
    let credits: f64 = grade.credits.trim().parse().ok()?;
    if !credits.is_finite() || credits <= 0.0 {
        return None;
    }

    let score_str = grade.total_score.trim();
    let (numeric_score, derived_gp, passed_non_gpa) = match score_str {
        "优秀" => (Some(95.0), Some(4.5), false),
        "良好" => (Some(85.0), Some(3.5), false),
        "中等" => (Some(75.0), Some(2.5), false),
        "及格" => (Some(65.0), Some(1.5), false),
        "不及格" => (Some(0.0), Some(0.0), false),
        "合格" | "通过" | "免修" => (None, None, true),
        other => match other.parse::<f64>() {
            Ok(s) if s.is_finite() && (0.0..=100.0).contains(&s) => {
                let gp = if s >= 60.0 { (s - 50.0) / 10.0 } else { 0.0 };
                (Some(s), Some(gp), false)
            }
            _ => (None, None, false),
        },
    };

    let effective_gp = if passed_non_gpa {
        None
    } else {
        grade
            .grade_point
            .filter(|jd| jd.is_finite() && *jd >= 0.0)
            .or(derived_gp)
    };

    let earned_credit = if passed_non_gpa {
        true
    } else if let Some(gp) = effective_gp {
        gp > 0.0
    } else {
        false
    };

    Some(EvaluatedGrade {
        term: grade.term.trim(),
        credits,
        effective_gp,
        numeric_score,
        passed_non_gpa,
        earned_credit,
    })
}

fn is_better_attempt(candidate: &EvaluatedGrade<'_>, existing: &EvaluatedGrade<'_>) -> bool {
    if candidate.earned_credit != existing.earned_credit {
        return candidate.earned_credit;
    }

    match (candidate.effective_gp, existing.effective_gp) {
        (Some(a), Some(b)) => {
            let ord = a.total_cmp(&b);
            if ord != std::cmp::Ordering::Equal {
                return ord == std::cmp::Ordering::Greater;
            }
        }
        (Some(_), None) => return true,
        (None, Some(_)) => return false,
        (None, None) => {}
    }

    match (candidate.numeric_score, existing.numeric_score) {
        (Some(a), Some(b)) => {
            let ord = a.total_cmp(&b);
            if ord != std::cmp::Ordering::Equal {
                return ord == std::cmp::Ordering::Greater;
            }
        }
        (Some(_), None) => return true,
        (None, Some(_)) => return false,
        (None, None) => {}
    }

    if candidate.passed_non_gpa != existing.passed_non_gpa {
        return candidate.passed_non_gpa;
    }

    candidate.term > existing.term
}

struct Accumulator {
    gp_weighted: f64,
    gpa_credits: f64,
    score_weighted: f64,
    score_credits: f64,
    total_credits: f64,
    course_count: u32,
}

impl Accumulator {
    fn new() -> Self {
        Self {
            gp_weighted: 0.0,
            gpa_credits: 0.0,
            score_weighted: 0.0,
            score_credits: 0.0,
            total_credits: 0.0,
            course_count: 0,
        }
    }

    fn push(&mut self, eval: &EvaluatedGrade<'_>) {
        if eval.earned_credit || eval.effective_gp.is_some() {
            self.course_count += 1;
        }
        if eval.earned_credit {
            self.total_credits += eval.credits;
        }
        if let Some(gp) = eval.effective_gp {
            self.gp_weighted += gp * eval.credits;
            self.gpa_credits += eval.credits;
        }
        if let Some(score) = eval.numeric_score {
            self.score_weighted += score * eval.credits;
            self.score_credits += eval.credits;
        }
    }

    fn gpa(&self) -> f64 {
        if self.gpa_credits > 0.0 {
            round4(self.gp_weighted / self.gpa_credits)
        } else {
            0.0
        }
    }

    fn weighted_average(&self) -> f64 {
        if self.score_credits > 0.0 {
            round4(self.score_weighted / self.score_credits)
        } else {
            0.0
        }
    }
}

/// Computes overall (retake-deduplicated) and per-term grade summaries using
/// the official WHUT 5-point undergraduate GPA scale.
pub fn compute_grade_summary(grades: &[GradeItem]) -> GradeSummary {
    let mut best_by_course: BTreeMap<String, EvaluatedGrade<'_>> = BTreeMap::new();
    let mut by_term: BTreeMap<String, Accumulator> = BTreeMap::new();

    for grade in grades {
        let Some(eval) = evaluate_grade(grade) else {
            continue;
        };

        by_term
            .entry(eval.term.to_string())
            .or_insert_with(Accumulator::new)
            .push(&eval);

        let code = grade.course_code.trim();
        let name = grade.course_name.trim();
        let dedup_key = if !code.is_empty() {
            format!("code:{code}")
        } else if !name.is_empty() {
            format!("name:{name}")
        } else {
            format!("id:{}", grade.id)
        };

        match best_by_course.get_mut(&dedup_key) {
            Some(existing) => {
                if is_better_attempt(&eval, existing) {
                    *existing = eval;
                }
            }
            None => {
                best_by_course.insert(dedup_key, eval);
            }
        }
    }

    let mut overall = Accumulator::new();
    for eval in best_by_course.values() {
        overall.push(eval);
    }

    let mut terms: Vec<TermGradeSummary> = by_term
        .into_iter()
        .map(|(term, acc)| TermGradeSummary {
            term,
            gpa: acc.gpa(),
            weighted_average: acc.weighted_average(),
            total_credits: round4(acc.total_credits),
            course_count: acc.course_count,
        })
        .collect();
    terms.sort_by(|a, b| b.term.cmp(&a.term));

    GradeSummary {
        overall_gpa: overall.gpa(),
        weighted_average: overall.weighted_average(),
        total_credits: round4(overall.total_credits),
        gpa_credits: round4(overall.gpa_credits),
        course_count: overall.course_count,
        terms,
    }
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Serialize)]
#[serde(rename_all = "camelCase")]
struct CourseMeeting {
    day: u8,
    section_start: u8,
    section_end: u8,
    #[serde(skip_serializing_if = "Option::is_none")]
    start_time: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    end_time: Option<String>,
    room: String,
    teacher: String,
}

type SlotKey = (u8, u8, u8, Option<String>, Option<String>);

impl CourseMeeting {
    fn slot(&self) -> SlotKey {
        (
            self.day,
            self.section_start,
            self.section_end,
            self.start_time.clone(),
            self.end_time.clone(),
        )
    }
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
struct Occurrence {
    week: u8,
    meeting: CourseMeeting,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CourseChangeDetail {
    previous: Option<CourseMeeting>,
    current: Option<CourseMeeting>,
    previous_weeks: Vec<u8>,
    current_weeks: Vec<u8>,
}

fn pad_hhmm(raw: &Option<String>) -> Option<String> {
    let trimmed = raw.as_deref()?.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.len() == 4 && trimmed.as_bytes().get(1) == Some(&b':') {
        Some(format!("0{trimmed}"))
    } else {
        Some(trimmed.to_string())
    }
}

fn section_start_clock(section_start: u8) -> Option<&'static str> {
    SECTION_TIMES
        .iter()
        .find(|&&(sec, _, _, _, _)| sec == section_start)
        .map(|&(_, start, _, _, _)| start)
}

fn upcoming_by_course(
    courses: &[CourseItem],
    term_start: &str,
    now_ms: i64,
) -> BTreeMap<String, BTreeSet<Occurrence>> {
    let mut by_course: BTreeMap<String, BTreeSet<Occurrence>> = BTreeMap::new();
    for course in courses {
        if course.source == "manual" || course.source == "lab" {
            continue;
        }
        if !(1..=7).contains(&course.day_of_week)
            || !(1..=MAX_SECTION).contains(&course.section_start)
            || !(course.section_start..=MAX_SECTION).contains(&course.section_end)
        {
            continue;
        }
        let start_time = pad_hhmm(&course.start_time);
        let end_time = pad_hhmm(&course.end_time);
        let Some(clock) = start_time
            .as_deref()
            .or_else(|| section_start_clock(course.section_start))
        else {
            continue;
        };

        let meeting = CourseMeeting {
            day: course.day_of_week,
            section_start: course.section_start,
            section_end: course.section_end,
            start_time: start_time.clone(),
            end_time,
            room: course.room.clone(),
            teacher: course.teacher.clone(),
        };

        let ws = course.week_start.max(1);
        let we = course.week_end.min(MAX_WEEK);
        for week in ws..=we {
            let Some(starts_at) = term_class_time_ms(term_start, week, course.day_of_week, clock)
            else {
                continue;
            };
            if starts_at <= now_ms {
                continue;
            }
            by_course
                .entry(course.name.clone())
                .or_default()
                .insert(Occurrence {
                    week,
                    meeting: meeting.clone(),
                });
        }
    }
    by_course
}

fn match_unique<F, A>(
    removed: &mut BTreeSet<Occurrence>,
    added: &mut BTreeSet<Occurrence>,
    matches: F,
    mut add_change: A,
) where
    F: Fn(&Occurrence, &Occurrence) -> bool,
    A: FnMut(Option<&Occurrence>, Option<&Occurrence>),
{
    let snapshot: Vec<Occurrence> = removed.iter().cloned().collect();
    for from in snapshot {
        if !removed.contains(&from) {
            continue;
        }
        let mut matched_to: Option<Occurrence> = None;
        let mut ambiguous = false;
        for to in added.iter() {
            if matches(&from, to) {
                if matched_to.is_some() {
                    ambiguous = true;
                    break;
                }
                matched_to = Some(to.clone());
            }
        }
        if ambiguous {
            continue;
        }
        let Some(to) = matched_to else {
            continue;
        };
        let reverse_count = removed.iter().filter(|other| matches(other, &to)).count();
        if reverse_count != 1 {
            continue;
        }
        removed.remove(&from);
        added.remove(&to);
        add_change(Some(&from), Some(&to));
    }
}

fn format_weeks(weeks: &[u8]) -> String {
    let ranges = weeks_to_ranges(weeks);
    if ranges.is_empty() {
        return String::new();
    }
    let parts: Vec<String> = ranges
        .into_iter()
        .map(|(s, e)| {
            if s == e {
                s.to_string()
            } else {
                format!("{s}-{e}")
            }
        })
        .collect();
    format!("第{}周", parts.join("、"))
}

fn weekday_cn(day: u8) -> &'static str {
    match day {
        1 => "周一",
        2 => "周二",
        3 => "周三",
        4 => "周四",
        5 => "周五",
        6 => "周六",
        7 => "周日",
        _ => "未知",
    }
}

fn format_slot(meeting: &CourseMeeting) -> String {
    let day = weekday_cn(meeting.day);
    match (&meeting.start_time, &meeting.end_time) {
        (Some(s), Some(e)) => format!("{day} {s}-{e}"),
        _ if meeting.section_start == meeting.section_end => {
            format!("{day} 第{}节", meeting.section_start)
        }
        _ => format!("{day} 第{}-{}节", meeting.section_start, meeting.section_end),
    }
}

fn room_or_placeholder(room: &str) -> &str {
    if room.trim().is_empty() {
        "待定"
    } else {
        room.trim()
    }
}

fn teacher_or_placeholder(teacher: &str) -> &str {
    if teacher.trim().is_empty() {
        "待定"
    } else {
        teacher.trim()
    }
}

fn format_change_summary(change: &CourseChangeDetail) -> String {
    match (&change.previous, &change.current) {
        (Some(prev), Some(curr)) => {
            if prev.slot() == curr.slot() {
                if prev.room == curr.room && prev.teacher == curr.teacher {
                    format!(
                        "周次调整：{} → {}",
                        format_weeks(&change.previous_weeks),
                        format_weeks(&change.current_weeks)
                    )
                } else {
                    let weeks = format_weeks(&change.current_weeks);
                    if prev.room != curr.room && prev.teacher == curr.teacher {
                        format!(
                            "{weeks} 教室变更：{} → {}",
                            room_or_placeholder(&prev.room),
                            room_or_placeholder(&curr.room)
                        )
                    } else if prev.room == curr.room && prev.teacher != curr.teacher {
                        format!(
                            "{weeks} 教师变更：{} → {}",
                            teacher_or_placeholder(&prev.teacher),
                            teacher_or_placeholder(&curr.teacher)
                        )
                    } else {
                        format!(
                            "{weeks} 教室/教师变更：{}({}) → {}({})",
                            room_or_placeholder(&prev.room),
                            teacher_or_placeholder(&prev.teacher),
                            room_or_placeholder(&curr.room),
                            teacher_or_placeholder(&curr.teacher)
                        )
                    }
                }
            } else {
                let weeks = if change.previous_weeks == change.current_weeks {
                    format_weeks(&change.current_weeks)
                } else {
                    format!(
                        "{}→{}",
                        format_weeks(&change.previous_weeks),
                        format_weeks(&change.current_weeks)
                    )
                };
                if prev.room != curr.room {
                    format!(
                        "{weeks} 时间调整：{} {} → {} {}",
                        format_slot(prev),
                        room_or_placeholder(&prev.room),
                        format_slot(curr),
                        room_or_placeholder(&curr.room)
                    )
                } else {
                    format!(
                        "{weeks} 时间调整：{} → {}",
                        format_slot(prev),
                        format_slot(curr)
                    )
                }
            }
        }
        (Some(prev), None) => format!(
            "{} 取消上课（{} {}）",
            format_weeks(&change.previous_weeks),
            format_slot(prev),
            room_or_placeholder(&prev.room)
        ),
        (None, Some(curr)) => format!(
            "{} 新增上课（{} {}）",
            format_weeks(&change.current_weeks),
            format_slot(curr),
            room_or_placeholder(&curr.room)
        ),
        (None, None) => String::new(),
    }
}

/// Diffs upcoming imported course occurrences using the upstream 3-phase unique matching algorithm.
pub fn diff_course_changes(
    previous: &[CourseItem],
    current: &[CourseItem],
    term_start: &str,
    now_ms: i64,
) -> Vec<CourseChangeNotice> {
    let before = upcoming_by_course(previous, term_start, now_ms);
    let after = upcoming_by_course(current, term_start, now_ms);

    let all_courses: BTreeSet<String> = before.keys().chain(after.keys()).cloned().collect();
    let mut notices = Vec::new();

    for course_name in all_courses {
        let old_set = before.get(&course_name).cloned().unwrap_or_default();
        let mut new_set = after.get(&course_name).cloned().unwrap_or_default();

        let mut removed = BTreeSet::new();
        for occ in old_set {
            if !new_set.remove(&occ) {
                removed.insert(occ);
            }
        }
        let mut added = new_set;

        let mut changes: BTreeMap<(Option<CourseMeeting>, Option<CourseMeeting>), CourseChangeDetail> =
            BTreeMap::new();
        let mut add_change = |from: Option<&Occurrence>, to: Option<&Occurrence>| {
            let key = (from.map(|o| o.meeting.clone()), to.map(|o| o.meeting.clone()));
            let entry = changes.entry(key).or_insert_with(|| CourseChangeDetail {
                previous: from.map(|o| o.meeting.clone()),
                current: to.map(|o| o.meeting.clone()),
                previous_weeks: Vec::new(),
                current_weeks: Vec::new(),
            });
            if let Some(f) = from {
                entry.previous_weeks.push(f.week);
            }
            if let Some(t) = to {
                entry.current_weeks.push(t.week);
            }
        };

        // Phase 1: identical week and slot (room/teacher change).
        match_unique(
            &mut removed,
            &mut added,
            |from, to| from.week == to.week && from.meeting.slot() == to.meeting.slot(),
            &mut add_change,
        );
        // Phase 2: identical week (day/section reschedule).
        match_unique(
            &mut removed,
            &mut added,
            |from, to| from.week == to.week,
            &mut add_change,
        );
        // Phase 3: identical slot, room, and teacher (week shift).
        match_unique(
            &mut removed,
            &mut added,
            |from, to| {
                from.meeting.slot() == to.meeting.slot()
                    && from.meeting.room == to.meeting.room
                    && from.meeting.teacher == to.meeting.teacher
            },
            &mut add_change,
        );

        let leftover_removed: Vec<Occurrence> = removed.into_iter().collect();
        for from in &leftover_removed {
            add_change(Some(from), None);
        }
        let leftover_added: Vec<Occurrence> = added.into_iter().collect();
        for to in &leftover_added {
            add_change(None, Some(to));
        }

        if changes.is_empty() {
            continue;
        }

        let mut details: Vec<CourseChangeDetail> = changes.into_values().collect();
        for d in &mut details {
            d.previous_weeks.sort_unstable();
            d.previous_weeks.dedup();
            d.current_weeks.sort_unstable();
            d.current_weeks.dedup();
        }

        let summary = details
            .iter()
            .map(format_change_summary)
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join("；");
        let detail_json = serde_json::to_string(&details).unwrap_or_else(|_| "[]".into());
        let id = format!(
            "academic:course:{}",
            serde_json::to_string(&(term_start, now_ms, &course_name)).unwrap_or_default()
        );

        notices.push(CourseChangeNotice {
            id,
            course_name,
            summary,
            detail_json,
            created_at_ms: now_ms,
        });
    }

    notices
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::term_class_time_ms;

    fn make_course(
        name: &str,
        room: &str,
        teacher: &str,
        day: u8,
        sections: (u8, u8),
        weeks: (u8, u8),
        source: &str,
    ) -> CourseItem {
        CourseItem {
            name: name.into(),
            room: room.into(),
            teacher: teacher.into(),
            day_of_week: day,
            section_start: sections.0,
            section_end: sections.1,
            week_start: weeks.0,
            week_end: weeks.1,
            start_time: None,
            end_time: None,
            time_mode: "sections".into(),
            note: None,
            seat: None,
            source: source.into(),
        }
    }

    fn make_grade(
        id: &str,
        term: &str,
        name: &str,
        code: &str,
        total_score: &str,
        credits: &str,
        grade_point: Option<f64>,
    ) -> GradeItem {
        GradeItem {
            id: id.into(),
            term: term.into(),
            course_name: name.into(),
            course_code: code.into(),
            course_nature: "必修".into(),
            total_score: total_score.into(),
            credits: credits.into(),
            grade_point,
            retake_label: String::new(),
        }
    }

    #[test]
    fn test_dedupe_courses_lab_overrides_single_overlapping_week_preserves_manual() {
        let imported = make_course("大学物理实验", "鉴主101", "王老师", 4, (8, 11), (1, 5), "imported");
        let manual = make_course("大学物理实验", "自习室", "自己", 4, (8, 11), (3, 3), "manual");
        let other_day = make_course("大学物理实验", "东院202", "赵老师", 2, (8, 11), (1, 5), "imported");
        let non_overlapping_sec =
            make_course("大学物理实验", "东院303", "孙老师", 4, (1, 2), (1, 5), "imported");
        let lab = CourseItem {
            note: Some("迈克尔逊干涉仪".into()),
            seat: Some(12),
            start_time: Some("14:00".into()),
            end_time: Some("17:30".into()),
            ..make_course("大学物理实验", "理学院301", "张老师", 4, (8, 10), (3, 3), "lab")
        };

        let result = dedupe_courses(vec![
            imported,
            manual.clone(),
            other_day.clone(),
            non_overlapping_sec.clone(),
            lab.clone(),
        ]);
        assert_eq!(result.len(), 6);

        // Imported weeks 1..=5 split around lab week 3 into 1..=2 and 4..=5
        assert_eq!(result[0].source, "imported");
        assert_eq!((result[0].week_start, result[0].week_end), (1, 2));
        assert_eq!(result[1].source, "imported");
        assert_eq!((result[1].week_start, result[1].week_end), (4, 5));

        // Manual, other day, non-overlapping section, and lab are all preserved verbatim
        assert_eq!(result[2], manual);
        assert_eq!(result[3], other_day);
        assert_eq!(result[4], non_overlapping_sec);
        assert_eq!(result[5], lab);

        // Imported completely covered by two lab weeks emits nothing for imported
        let fully_covered = make_course("电路实验", "A1", "A", 1, (1, 2), (2, 3), "imported");
        let lab2 = make_course("电路实验", "L1", "L", 1, (1, 2), (2, 2), "lab");
        let lab3 = make_course("电路实验", "L2", "L", 1, (2, 3), (3, 3), "lab");
        let covered_out = dedupe_courses(vec![fully_covered, lab2.clone(), lab3.clone()]);
        assert_eq!(covered_out, vec![lab2, lab3]);
    }

    #[test]
    fn test_compute_grade_summary_whut_5_point_scale_jd_precedence_retake_dedup_and_pass_fail() {
        let grades = vec![
            // CS101 failed in term 1, retaken in term 2 with explicit JD precedence (3.8 beats formula 3.2)
            make_grade("1", "2024-2025-1", "数据结构", "CS101", "55", "4", None),
            make_grade("2", "2024-2025-2", "数据结构", "CS101", "82", "4", Some(3.8)),
            // MATH101 numeric formula: (90 - 50) / 10 = 4.0
            make_grade("3", "2024-2025-1", "高等数学", "MATH101", "90", "5", None),
            // 5-level Chinese labels without JD: 优秀 => 4.5 / 95.0, 不及格 => 0.0 / 0.0
            make_grade("4", "2024-2025-2", "课程设计", "DES101", "优秀", "2", None),
            make_grade("5", "2024-2025-1", "概率论", "MATH201", "不及格", "3", None),
            // 2-level pass counts in total_credits but excluded from gpa_credits & weighted_average
            make_grade("6", "2024-2025-2", "体育", "PE101", "合格", "1", None),
            make_grade("7", "2024-2025-2", "入学教育", "EDU101", "通过", "0.5", None),
            make_grade("8", "2024-2025-2", "英语免修", "ENG101", "免修", "2", None),
            // Pending / absent excluded from both earned credits and GPA denominator
            make_grade("9", "2024-2025-2", "形势政策", "POL101", "缓考", "1", None),
            make_grade("10", "2024-2025-2", "选修课", "OPT101", "旷考", "1", None),
            // Invalid credits ignored
            make_grade("11", "2024-2025-2", "无效学分", "BAD101", "99", "0", None),
            make_grade("12", "2024-2025-2", "非数字学分", "BAD102", "99", "N/A", None),
        ];

        let summary = compute_grade_summary(&grades);
        // Deduplicated GPA courses: CS101 (4 cr, jd=3.8, score=82), MATH101 (5 cr, jd=4.0, score=90),
        // DES101 (2 cr, jd=4.5, score=95), MATH201 (3 cr, jd=0.0, score=0).
        // gpa_credits = 4 + 5 + 2 + 3 = 14.0
        // total_credits = 4 + 5 + 2 + 1 + 0.5 + 2 = 14.5 (MATH201 failed, 缓考/旷考 excluded)
        // weighted_gp = 4*3.8 + 5*4.0 + 2*4.5 + 3*0.0 = 15.2 + 20.0 + 9.0 = 44.2 => 3.1571
        // weighted_score = 4*82 + 5*90 + 2*95 + 3*0 = 328 + 450 + 190 = 968 => 69.1429
        assert_eq!(summary.course_count, 7);
        assert_eq!(summary.gpa_credits, 14.0);
        assert_eq!(summary.total_credits, 14.5);
        assert!(
            (summary.overall_gpa - 3.1571).abs() < 1e-4,
            "gpa={}",
            summary.overall_gpa
        );
        assert!(
            (summary.weighted_average - 69.1429).abs() < 1e-4,
            "avg={}",
            summary.weighted_average
        );

        // Terms sorted descending
        assert_eq!(summary.terms.len(), 2);
        assert_eq!(summary.terms[0].term, "2024-2025-2");
        assert_eq!(summary.terms[1].term, "2024-2025-1");
        // Term 2024-2025-1 includes CS101(55, 4cr, 0), MATH101(90, 5cr, 4.0), MATH201(不及格, 3cr, 0)
        assert_eq!(summary.terms[1].total_credits, 5.0);
        assert!((summary.terms[1].gpa - (20.0 / 12.0)).abs() < 1e-3);

        // Empty input never yields NaN
        let empty = compute_grade_summary(&[]);
        assert_eq!(empty.overall_gpa, 0.0);
        assert_eq!(empty.weighted_average, 0.0);
        assert_eq!(empty.total_credits, 0.0);
        assert_eq!(empty.gpa_credits, 0.0);
        assert_eq!(empty.course_count, 0);
        assert!(empty.terms.is_empty());
    }

    #[test]
    fn test_diff_course_changes_three_phase_matching_and_ignores_past_classes() {
        let term_start = "2026-03-02";
        // now = Week 2 Monday 09:00 UTC+8 (so Week 1 classes and Week 2 Mon 08:00 are in the past!)
        let now_ms = term_class_time_ms(term_start, 2, 1, "09:00").expect("now_ms");

        let previous = vec![
            // Past class changed room -> MUST be ignored
            make_course("高数", "博学北楼101", "张老师", 1, (1, 2), (1, 1), "imported"),
            // Manual and lab -> MUST be ignored
            make_course("手动课", "A101", "M", 3, (1, 2), (3, 3), "manual"),
            make_course("实验课", "L101", "L", 3, (1, 2), (3, 3), "lab"),
            // Phase 1: room change in weeks 3-5 (identical week & slot)
            make_course("高数", "南湖博学北楼201", "张老师", 2, (1, 2), (3, 5), "imported"),
            // Phase 2: day/section reschedule in week 6 (identical week, different slot & room)
            make_course("线代", "鉴主101", "李老师", 2, (3, 4), (6, 6), "imported"),
            // Phase 3: week shift from week 7 to week 8 (identical slot, room, teacher)
            make_course("大物", "西教201", "王老师", 4, (1, 2), (7, 7), "imported"),
            // Cancelled future class
            make_course("取消课", "东院101", "赵老师", 5, (1, 2), (4, 4), "imported"),
        ];

        let current = vec![
            // Past class room changed -> MUST be ignored
            make_course("高数", "新教室999", "张老师", 1, (1, 2), (1, 1), "imported"),
            make_course("手动课", "B202", "M", 3, (1, 2), (3, 3), "manual"),
            make_course("实验课", "L202", "L", 3, (1, 2), (3, 3), "lab"),
            // Phase 1 target
            make_course("高数", "鉴湖主楼305", "张老师", 2, (1, 2), (3, 5), "imported"),
            // Phase 2 target
            make_course("线代", "鉴主202", "李老师", 3, (5, 6), (6, 6), "imported"),
            // Phase 3 target
            make_course("大物", "西教201", "王老师", 4, (1, 2), (8, 8), "imported"),
            // Newly added future class
            make_course("新增课", "南湖301", "钱老师", 5, (3, 4), (4, 4), "imported"),
        ];

        let notices = diff_course_changes(&previous, &current, term_start, now_ms);
        assert_eq!(notices.len(), 5, "notices={notices:?}");

        let find = |name: &str| {
            notices
                .iter()
                .find(|n| n.course_name == name)
                .unwrap_or_else(|| panic!("missing notice for {name}"))
        };

        let gaoshu = find("高数");
        assert!(gaoshu.summary.contains("第3-5周"), "{}", gaoshu.summary);
        assert!(
            gaoshu.summary.contains("南湖博学北楼201"),
            "{}",
            gaoshu.summary
        );
        assert!(gaoshu.summary.contains("鉴湖主楼305"), "{}", gaoshu.summary);
        let gaoshu_detail: serde_json::Value =
            serde_json::from_str(&gaoshu.detail_json).expect("valid detail_json");
        assert_eq!(gaoshu_detail.as_array().expect("array").len(), 1);
        assert_eq!(
            gaoshu_detail[0]["previousWeeks"],
            serde_json::json!([3, 4, 5])
        );
        assert_eq!(
            gaoshu_detail[0]["currentWeeks"],
            serde_json::json!([3, 4, 5])
        );

        let xiandai = find("线代");
        assert!(xiandai.summary.contains("第6周"), "{}", xiandai.summary);
        assert!(xiandai.summary.contains("周二"), "{}", xiandai.summary);
        assert!(xiandai.summary.contains("周三"), "{}", xiandai.summary);

        let dawu = find("大物");
        assert!(dawu.summary.contains("周次调整"), "{}", dawu.summary);
        assert!(dawu.summary.contains("第7周"), "{}", dawu.summary);
        assert!(dawu.summary.contains("第8周"), "{}", dawu.summary);
        let dawu_detail: serde_json::Value =
            serde_json::from_str(&dawu.detail_json).expect("valid detail_json");
        assert_eq!(dawu_detail[0]["previousWeeks"], serde_json::json!([7]));
        assert_eq!(dawu_detail[0]["currentWeeks"], serde_json::json!([8]));

        assert!(find("取消课").summary.contains("取消"));
        assert!(find("新增课").summary.contains("新增"));
    }

    #[test]
    fn test_pass_fail_grades_with_explicit_zero_jd_do_not_corrupt_gpa_or_retakes() {
        let grades = vec![
            // Pass/fail with explicit JD: 0.0 must stay excluded from GPA denominator & weighted average
            make_grade("1", "2025-2026-1", "体育", "PE101", "合格", "1", Some(0.0)),
            make_grade("2", "2025-2026-1", "安全教育", "SEC101", "通过", "0.5", Some(0.0)),
            make_grade("3", "2025-2026-1", "英语免修", "ENG101", "免修", "2", Some(0.0)),
            // Valid GPA course: 4 cr * 4.0 = 16.0
            make_grade("4", "2025-2026-1", "数据结构", "CS101", "90", "4", Some(4.0)),
            // Failing attempt (Some(0.0)) followed by 合格 (Some(0.0)) -> 合格 MUST win
            make_grade("5", "2025-2026-1", "劳动教育", "LAB101", "不及格", "1", Some(0.0)),
            make_grade("6", "2025-2026-2", "劳动教育", "LAB101", "合格", "1", Some(0.0)),
            // Reverse order: 合格 (Some(0.0)) followed by failing (Some(0.0)) -> 合格 MUST still win
            make_grade("7", "2025-2026-1", "形势政策", "POL101", "合格", "1", Some(0.0)),
            make_grade("8", "2025-2026-2", "形势政策", "POL101", "不及格", "1", Some(0.0)),
        ];

        let summary = compute_grade_summary(&grades);
        assert_eq!(summary.course_count, 6);
        assert_eq!(summary.gpa_credits, 4.0);
        assert_eq!(summary.total_credits, 9.5); // 1 + 0.5 + 2 + 4 + 1 + 1
        assert!((summary.overall_gpa - 4.0).abs() < 1e-4, "gpa={}", summary.overall_gpa);
        assert!(
            (summary.weighted_average - 90.0).abs() < 1e-4,
            "avg={}",
            summary.weighted_average
        );

        // Term 2025-2026-1 still counts LAB101 fail in that term's GPA, but excludes PE/SEC/ENG/POL pass/fail
        let term1 = summary
            .terms
            .iter()
            .find(|t| t.term == "2025-2026-1")
            .expect("term1");
        assert_eq!(term1.total_credits, 8.5); // 1 + 0.5 + 2 + 4 + 1
        assert!((term1.gpa - (16.0 / 5.0)).abs() < 1e-4, "term1.gpa={}", term1.gpa);
    }
}
