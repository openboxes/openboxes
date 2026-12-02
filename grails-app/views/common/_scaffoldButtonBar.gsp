<div class="buttonBar">
    <g:link class="button" action="index">
        <i class="ri-list-unordered align-middle mr-1"></i>
        <g:message code="default.list.label" args="[entityName]"/>
    </g:link>
    <scaffold:ifEditable>
        <g:link class="button" action="create">
            <i class="ri-add-line align-middle mr-1"></i>
            <g:message code="default.add.label" args="[entityName]"/>
        </g:link>
    </scaffold:ifEditable>
</div>
