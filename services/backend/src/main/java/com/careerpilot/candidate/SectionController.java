package com.careerpilot.candidate;

import com.careerpilot.identity.CurrentUser;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The same four endpoints for each section of the profile (v1.0 blueprint, section 8.3; amendment, section 10).
 * The sections are the classes below. Each one sees and changes only the candidate's own rows: another
 * candidate's id gets {@code PROFILE_ITEM_NOT_FOUND}, as an id that does not exist does.
 */
abstract class SectionController<I, O> {

    private final SectionService sections;
    private final Section<I, O> section;

    SectionController(SectionService sections, Section<I, O> section) {
        this.sections = sections;
        this.section = section;
    }

    @GetMapping
    List<O> list(@AuthenticationPrincipal CurrentUser user) {
        return sections.list(user, section);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    O add(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody I item) {
        return sections.add(user, section, item);
    }

    /** Replaces the row: a field that is left out is saved as "not given". */
    @PutMapping("/{id}")
    O change(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @Valid @RequestBody I item) {
        return sections.change(user, section, id, item);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        sections.remove(user, section, id);
    }

    @RestController
    @RequestMapping("/api/v1/candidate/skills")
    static class Skills extends SectionController<SkillDetails, Skill> {

        Skills(SectionService sections) {
            super(sections, Sections.SKILLS);
        }
    }

    @RestController
    @RequestMapping("/api/v1/candidate/projects")
    static class Projects extends SectionController<ProjectDetails, Project> {

        Projects(SectionService sections) {
            super(sections, Sections.PROJECTS);
        }
    }

    @RestController
    @RequestMapping("/api/v1/candidate/experiences")
    static class Experiences extends SectionController<ExperienceDetails, Experience> {

        Experiences(SectionService sections) {
            super(sections, Sections.EXPERIENCES);
        }
    }

    @RestController
    @RequestMapping("/api/v1/candidate/education")
    static class EducationList extends SectionController<EducationDetails, Education> {

        EducationList(SectionService sections) {
            super(sections, Sections.EDUCATION);
        }
    }

    @RestController
    @RequestMapping("/api/v1/candidate/certifications")
    static class Certifications extends SectionController<CertificationDetails, Certification> {

        Certifications(SectionService sections) {
            super(sections, Sections.CERTIFICATIONS);
        }
    }
}
