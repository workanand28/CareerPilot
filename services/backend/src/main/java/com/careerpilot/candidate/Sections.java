package com.careerpilot.candidate;

import com.careerpilot.candidate.Section.Columns;
import com.careerpilot.candidate.Section.Duplicate;
import com.careerpilot.common.error.ErrorCode;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The five sections of the profile (v1.0 blueprint, section 2.4), in the tables of revision 3. The limits keep
 * each copy in the profile's history small.
 */
final class Sections {

    static final Section<SkillDetails, Skill> SKILLS = new Section<>(
            "skills", "candidate_skills", 100, "lower(skill_name), id",
            new Columns<SkillDetails>()
                    .put("skill_name", SkillDetails::name)
                    .put("proficiency", SkillDetails::proficiency)
                    .put("years_of_experience", SkillDetails::yearsOfExperience)
                    .put("evidence", SkillDetails::evidence)
                    .build(),
            (row, number) -> new Skill(
                    id(row),
                    row.getString("skill_name"),
                    row.getString("proficiency"),
                    row.getBigDecimal("years_of_experience"),
                    row.getString("evidence"),
                    row.getString("origin"),
                    row.getString("fact_status")),
            // "Java" and "java" are one skill.
            new Duplicate("lower(skill_name) = lower(:skill_name)", ErrorCode.SKILL_EXISTS));

    static final Section<ProjectDetails, Project> PROJECTS = new Section<>(
            "projects", "candidate_projects", 30, "end_date DESC NULLS FIRST, start_date DESC NULLS LAST, id",
            new Columns<ProjectDetails>()
                    .put("project_name", ProjectDetails::name)
                    .put("description", ProjectDetails::description)
                    .put("personal_contribution", ProjectDetails::personalContribution)
                    .put("technologies", project -> project.technologies().toArray(String[]::new))
                    .put("project_url", ProjectDetails::url)
                    .put("start_date", ProjectDetails::startDate)
                    .put("end_date", ProjectDetails::endDate)
                    .build(),
            (row, number) -> new Project(
                    id(row),
                    row.getString("project_name"),
                    row.getString("description"),
                    row.getString("personal_contribution"),
                    texts(row.getArray("technologies")),
                    row.getString("project_url"),
                    date(row, "start_date"),
                    date(row, "end_date"),
                    row.getString("origin"),
                    row.getString("fact_status")),
            null);

    static final Section<ExperienceDetails, Experience> EXPERIENCES = new Section<>(
            "jobs", "candidate_experiences", 30, "end_date DESC NULLS FIRST, start_date DESC NULLS LAST, id",
            new Columns<ExperienceDetails>()
                    .put("employer", ExperienceDetails::employer)
                    .put("title", ExperienceDetails::title)
                    .put("employment_type", ExperienceDetails::employmentType)
                    .put("start_date", ExperienceDetails::startDate)
                    .put("end_date", ExperienceDetails::endDate)
                    .put("responsibilities", ExperienceDetails::responsibilities)
                    .build(),
            (row, number) -> new Experience(
                    id(row),
                    row.getString("employer"),
                    row.getString("title"),
                    row.getString("employment_type"),
                    date(row, "start_date"),
                    date(row, "end_date"),
                    row.getString("responsibilities"),
                    row.getString("origin"),
                    row.getString("fact_status")),
            null);

    static final Section<EducationDetails, Education> EDUCATION = new Section<>(
            "schools and degrees", "candidate_education", 20,
            "graduation_year DESC NULLS LAST, end_date DESC NULLS LAST, start_date DESC NULLS LAST, id",
            new Columns<EducationDetails>()
                    .put("institution", EducationDetails::institution)
                    .put("degree", EducationDetails::degree)
                    .put("discipline", EducationDetails::discipline)
                    .put("start_date", EducationDetails::startDate)
                    .put("end_date", EducationDetails::endDate)
                    .put("graduation_year", EducationDetails::graduationYear)
                    .build(),
            (row, number) -> new Education(
                    id(row),
                    row.getString("institution"),
                    row.getString("degree"),
                    row.getString("discipline"),
                    date(row, "start_date"),
                    date(row, "end_date"),
                    row.getObject("graduation_year", Integer.class),
                    row.getString("origin"),
                    row.getString("fact_status")),
            null);

    static final Section<CertificationDetails, Certification> CERTIFICATIONS = new Section<>(
            "certifications", "candidate_certifications", 30, "issued_on DESC NULLS LAST, lower(name), id",
            new Columns<CertificationDetails>()
                    .put("name", CertificationDetails::name)
                    .put("issuer", CertificationDetails::issuer)
                    .put("issued_on", CertificationDetails::issuedOn)
                    .build(),
            (row, number) -> new Certification(
                    id(row),
                    row.getString("name"),
                    row.getString("issuer"),
                    date(row, "issued_on"),
                    row.getString("origin"),
                    row.getString("fact_status")),
            null);

    private Sections() {
    }

    private static UUID id(ResultSet row) throws SQLException {
        return row.getObject("id", UUID.class);
    }

    private static LocalDate date(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDate.class);
    }

    private static List<String> texts(Array array) throws SQLException {
        return List.of((String[]) array.getArray());
    }
}
